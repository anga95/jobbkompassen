import { useEffect, useState } from "react";
import type { ApplicationDocument } from "./ApplicationDocuments";
import { ScreeningDrafts } from "./ScreeningDrafts";

const api = "/api/distance-jobs";
const cvPreference = "jobbkompassen-distance-cv";
const unconfirmed = "Distans ej bekräftad";

type DistanceListing = {
  id: string;
  ad: {
    title: string; employer: string; locations: string[]; role: string; mode: string;
    evidence: string; deadline: string; source: string; url: string; applicationUrl?: string;
  };
  active: boolean;
  saved: boolean;
  score: number | null;
  reason: string | null;
  gap: string | null;
  provider: string | null;
  model: string | null;
};

type Progress = {
  running: boolean; message: string; ranked: number; pending: number;
  incompleteSources: string[]; updatedAt: string | null;
  startedAt: string | null; finishedAt: string | null;
};

type Listings = { jobs: DistanceListing[]; progress: Progress; rankingConfigured: boolean };

function RunDuration({ startedAt, finishedAt }: { startedAt: string; finishedAt: string | null }) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (finishedAt) return;
    setNow(Date.now());
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, [startedAt, finishedAt]);

  const end = finishedAt ? Date.parse(finishedAt) : now;
  const seconds = Math.max(0, Math.floor((end - Date.parse(startedAt)) / 1000));
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor(seconds / 60) % 60;
  const duration = [hours > 0 && `${hours} tim`, (hours > 0 || minutes > 0) && `${minutes} min`, `${seconds % 60} s`]
    .filter(Boolean).join(" ");
  return <p className="count">{finishedAt ? "Total tid" : "Tid hittills"} {duration}</p>;
}

export function DistanceJobs({ active, documents }: { active: boolean; documents: ApplicationDocument[] }) {
  const [listings, setListings] = useState<Listings>();
  const [cvChoice, setCvChoice] = useState(() => localStorage.getItem(cvPreference));
  const [location, setLocation] = useState("");
  const [savedOnly, setSavedOnly] = useState(false);
  const [includeUnconfirmed, setIncludeUnconfirmed] = useState(false);
  const [revision, setRevision] = useState(0);
  const [starting, setStarting] = useState(false);
  const [saving, setSaving] = useState<string>();
  const [loadError, setLoadError] = useState(false);
  const [actionError, setActionError] = useState("");
  const [preferences, setPreferences] = useState<string>();
  const [preferenceError, setPreferenceError] = useState("");
  const [preferenceBusy, setPreferenceBusy] = useState(false);
  const [preferenceSaved, setPreferenceSaved] = useState(false);
  const cvs = documents.filter((document) => document.kind === "CV");
  const cvId = cvs.find((cv) => String(cv.id) === cvChoice)?.id
    ?? (cvChoice === null && cvs.length === 1 ? cvs[0].id : undefined);

  useEffect(() => {
    if (!active) return;
    const controller = new AbortController();
    let timer: number | undefined;
    async function load() {
      try {
        const response = await fetch(cvId ? `${api}?cvId=${cvId}` : api, {
          signal: AbortSignal.any([controller.signal, AbortSignal.timeout(12000)]),
        });
        if (!response.ok) throw new Error();
        const data: Listings = await response.json();
        if (controller.signal.aborted) return;
        setListings(data);
        setLoadError(false);
        if (data.progress.running) timer = window.setTimeout(load, 3000);
      } catch {
        if (controller.signal.aborted) return;
        setLoadError(true);
        timer = window.setTimeout(load, 5000);
      }
    }
    void load();
    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
  }, [active, cvId, revision]);

  async function refresh(rank: boolean, jobId?: string) {
    setStarting(true);
    setActionError("");
    try {
      const response = await fetch(jobId ? `${api}/${encodeURIComponent(jobId)}/assessment` : `${api}/refresh`, {
        method: "POST", headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ cvId: rank ? cvId : null }), signal: AbortSignal.timeout(12000),
      });
      if (response.status === 409) {
        setActionError("En uppdatering pågår redan.");
      } else if (response.status === 401) {
        setActionError("Anslut ChatGPT under CV och brev och försök igen.");
      } else {
        if (!response.ok) throw new Error();
        const progress: Progress = await response.json();
        setListings((current) => current && { ...current, progress });
      }
    } catch {
      setActionError("Kunde inte starta uppdateringen.");
    } finally {
      setRevision((current) => current + 1);
      setStarting(false);
    }
  }

  async function loadPreferences() {
    setPreferenceBusy(true);
    setPreferenceError("");
    try {
      const response = await fetch(`${api}/preferences`, { signal: AbortSignal.timeout(12000) });
      if (!response.ok) throw new Error();
      const data: { text: string } = await response.json();
      setPreferences(data.text);
    } catch {
      setPreferenceError("Kunde inte läsa dina önskemål.");
    } finally {
      setPreferenceBusy(false);
    }
  }

  async function savePreferences() {
    setPreferenceBusy(true);
    setPreferenceError("");
    setPreferenceSaved(false);
    try {
      const response = await fetch(`${api}/preferences`, {
        method: "PUT", headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ text: preferences }), signal: AbortSignal.timeout(12000),
      });
      if (!response.ok) throw new Error();
      const data: { text: string } = await response.json();
      setPreferences(data.text);
      setPreferenceSaved(true);
      setRevision(current => current + 1);
    } catch {
      setPreferenceError("Kunde inte spara dina önskemål.");
    } finally {
      setPreferenceBusy(false);
    }
  }

  async function save(job: DistanceListing) {
    setSaving(job.id);
    setActionError("");
    try {
      const response = await fetch(`${api}/${job.id}/saved`, {
        method: "PUT", headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ saved: !job.saved }), signal: AbortSignal.timeout(12000),
      });
      if (!response.ok) throw new Error();
      setListings((current) => current && {
        ...current, jobs: current.jobs.map((item) => item.id === job.id ? { ...item, saved: !job.saved } : item),
      });
    } catch {
      setActionError("Ändringen i sparlistan kunde inte bekräftas.");
    } finally {
      setSaving(undefined);
      setRevision((current) => current + 1);
    }
  }

  const jobs = listings?.jobs ?? [];
  const locations = [...new Set(jobs.flatMap((job) => job.ad.locations))].sort((a, b) => a.localeCompare(b, "sv"));
  const visibleJobs = jobs.filter((job) => (!location || job.ad.locations.includes(location))
    && (savedOnly ? job.saved : job.active && (includeUnconfirmed || job.ad.mode !== unconfirmed)));
  const progress = listings?.progress;
  const busy = starting || !!progress?.running;

  return (
    <section aria-labelledby="distance-heading">
      <h2 id="distance-heading">Test- och utvecklarjobb i Sverige</h2>
      <div className="job-search-controls distance-controls">
        <label>CV för rangordning
          <select value={cvId ?? ""} disabled={busy} onChange={(event) => {
            setCvChoice(event.target.value);
            localStorage.setItem(cvPreference, event.target.value);
          }}>
            <option value="">Välj CV</option>
            {cvs.map((cv) => <option key={cv.id} value={cv.id}>{cv.title}</option>)}
          </select>
        </label>
        <div className="actions">
          <button type="button" className="secondary" disabled={busy || !listings} onClick={() => void refresh(false)}>Uppdatera annonser</button>
          <button type="button" disabled={busy || !cvId || !listings?.rankingConfigured}
            onClick={() => void refresh(true)}>Uppdatera och rangordna med ChatGPT</button>
        </div>
      </div>
      {listings && (!cvId || !listings.rankingConfigured) && <p className="count">
        {listings.rankingConfigured ? "Välj ett CV från dokumentbiblioteket för att få en matchningspoäng."
          : "Anslut ChatGPT under CV och brev för att rangordna annonser."}
      </p>}
      <p className="count">Vid rangordning skickas annonstext, valt CV, dina önskemål och erfarenhetsprofilen till ChatGPT.</p>
      <details className="screening-inputs" onToggle={event => {
        if (event.currentTarget.open && preferences === undefined && !preferenceBusy) void loadPreferences();
      }}>
        <summary>Önskemål för rangordning</summary>
        {preferences !== undefined && <>
          <label>Vad ska väga tyngre, till exempel roller, teknik eller distans?
            <textarea rows={3} maxLength={6000} disabled={busy || preferenceBusy} value={preferences} onChange={event => {
              setPreferences(event.target.value);
              setPreferenceSaved(false);
            }} />
          </label>
          <button type="button" className="secondary" disabled={busy || preferenceBusy}
            onClick={() => void savePreferences()}>Spara önskemål</button>
        </>}
        {preferenceError && <p className="error" role="alert">{preferenceError}</p>}
        {preferenceSaved && <p role="status">Önskemålen används vid nästa rangordning.</p>}
      </details>
      <div role="status" aria-live="polite">
        {progress?.message && <p>{progress.message} {progress.pending > 0 && `${progress.ranked} av ${progress.pending} bedömda.`}</p>}
        {progress?.incompleteSources.length ? <p>Ofullständig hämtning från {progress.incompleteSources.join(", ")}. Tidigare annonser från de källorna finns kvar.</p> : null}
      </div>
      {active && progress?.startedAt && <RunDuration startedAt={progress.startedAt} finishedAt={progress.finishedAt} />}
      {actionError && <p className="error" role="alert">{actionError}</p>}
      {loadError && <p className="error" role="alert">Kunde inte läsa distansjobben. Försöker igen.</p>}
      {listings && <>
        <div className="job-search-controls distance-controls">
          <label>Arbetsort
            <select value={location} onChange={(event) => setLocation(event.target.value)}>
              <option value="">Alla orter</option>
              {location && !locations.includes(location) && <option>{location}</option>}
              {locations.map((place) => <option key={place}>{place}</option>)}
            </select>
          </label>
          <label className="distance-checkbox"><input type="checkbox" checked={savedOnly}
            onChange={(event) => setSavedOnly(event.target.checked)} /> Sparade ({jobs.filter((job) => job.saved).length})</label>
          {!savedOnly && <label className="distance-checkbox"><input type="checkbox" checked={includeUnconfirmed}
            onChange={(event) => setIncludeUnconfirmed(event.target.checked)} /> Visa även jobb med obekräftad distans</label>}
        </div>
        <p className="count">{visibleJobs.length} annonser
          {progress?.updatedAt && ` · Uppdaterade ${new Date(progress.updatedAt).toLocaleString("sv-SE")}`}
        </p>
        {visibleJobs.length === 0 && <p>{savedOnly ? "Inga sparade annonser matchar filtret." : "Inga annonser att visa."}</p>}
        <ul className="distance-list">
          {visibleJobs.map((job) => <li key={job.id}>
            <div className="section-heading">
              <h3><a href={job.ad.url} target="_blank" rel="noopener noreferrer">{job.ad.title} ↗</a></h3>
              {job.score != null && <span title={job.model ?? undefined} className="badge">
                CV-matchning {job.score}/100 · {job.provider}
              </span>}
            </div>
            <p>{[job.ad.employer, job.ad.locations.join(", "), job.ad.role, job.ad.mode].filter(Boolean).join(" · ")}</p>
            {job.ad.evidence && <p className="count">{job.ad.evidence}</p>}
            {job.reason && <p>{job.reason}{job.gap && <> <strong>Viktig lucka</strong> {job.gap}</>}</p>}
            <p className="count">{job.ad.source}
              {job.ad.deadline && ` · Sista ansökningsdag ${job.ad.deadline.slice(0, 10)}`}
              {!job.active && " · Inte längre i källans aktuella lista"}
            </p>
            <div className="actions">
              {job.ad.applicationUrl && <a href={job.ad.applicationUrl} target="_blank" rel="noopener noreferrer">Till ansökan ↗</a>}
              <button type="button" className="secondary" aria-pressed={job.saved} disabled={saving !== undefined}
                onClick={() => void save(job)}>{job.saved ? "Ta bort från sparlista" : "Spara"}</button>
              {job.saved && <button type="button" className="secondary" disabled={busy || !cvId || !listings.rankingConfigured}
                onClick={() => void refresh(true, job.id)}>Bedöm med ChatGPT</button>}
            </div>
            {job.saved && <ScreeningDrafts key={cvId} url={`${api}/${encodeURIComponent(job.id)}/screening`}
              cvId={cvId} configured={listings.rankingConfigured} />}
          </li>)}
        </ul>
      </>}
    </section>
  );
}
