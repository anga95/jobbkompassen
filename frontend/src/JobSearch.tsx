import { Fragment, useEffect, useState, type FormEvent } from "react";
import type { ApplicationDocument } from "./ApplicationDocuments";
import { ScreeningDrafts } from "./ScreeningDrafts";

export type JobAd = {
  id: string;
  title: string | null;
  employer: string | null;
  publicationDate: string | null;
  applicationDeadline: string | null;
  occupationField: string | null;
  it: boolean;
  advertisementUrl: string | null;
};
type SearchResult = { jobs: JobAd[]; truncated: boolean };
export type SavedAdvertisement = JobAd & { text: string | null };
type Sort = "newest" | "oldest" | "deadline-first" | "deadline-last";
type FilterChoice = { key: string; label: string; count: number };
const itArea = "Data/IT";
const itKey = choiceKey(itArea);
const unspecified = "Ej angivet";
export const savedApi = "/api/saved-advertisements";

function choiceKey(label: string) {
  return label.toLocaleLowerCase("sv-SE");
}

function employerName(job: JobAd) {
  return job.employer?.trim() || unspecified;
}

function occupationName(job: JobAd) {
  return job.it ? itArea : job.occupationField?.trim() || unspecified;
}

function getChoices(labels: string[], included: string[] = []): FilterChoice[] {
  const choices = new Map<string, FilterChoice>();
  included.forEach((label) => choices.set(choiceKey(label), { key: choiceKey(label), label, count: 0 }));
  for (const label of labels) {
    const key = choiceKey(label);
    const choice = choices.get(key);
    if (choice) choice.count++;
    else choices.set(key, { key, label, count: 1 });
  }
  return [...choices.values()].sort((a, b) => a.label.localeCompare(b.label, "sv"));
}

function JobFilter({ name, choices, selected, onChange, otherAreas }: {
  name: string;
  choices: FilterChoice[];
  selected: string[];
  onChange: (keys: string[]) => void;
  otherAreas?: string[];
}) {
  return (
    <details className="job-filter">
      <summary>{name} · {selected.length ? `${selected.length} ${selected.length === 1 ? "vald" : "valda"}` : "Alla"}</summary>
      <div className="actions">
        <button type="button" className="secondary" disabled={!selected.length} onClick={() => onChange([])}>Rensa val</button>
        {otherAreas && (
          <button type="button" className="secondary" disabled={!otherAreas.length} onClick={() => onChange(otherAreas)}>Välj övriga</button>
        )}
      </div>
      <fieldset className="job-filter-choices">
        <legend className="sr-only">{name}</legend>
        {choices.map(({ key, label, count }) => (
          <label key={key}>
            <input type="checkbox" checked={selected.includes(key)} onChange={(event) => {
              onChange(event.currentTarget.checked ? [...selected, key] : selected.filter((item) => item !== key));
            }} />
            <span>{label} <span className="count">({count})</span></span>
          </label>
        ))}
      </fieldset>
    </details>
  );
}

function compareDates(a: string | null, b: string | null, direction: 1 | -1) {
  if (!a || !b) return Number(!a) - Number(!b);
  return direction * a.localeCompare(b);
}

function compareJobs(a: JobAd, b: JobAd, sort: Sort) {
  if (sort === "newest" || sort === "oldest") {
    return compareDates(a.publicationDate, b.publicationDate, sort === "newest" ? -1 : 1);
  }
  return compareDates(a.applicationDeadline, b.applicationDeadline, sort === "deadline-first" ? 1 : -1)
    || compareDates(a.publicationDate, b.publicationDate, -1);
}

function JobDate({ value }: { value: string | null }) {
  return value ? <time dateTime={value}>{value.slice(0, 10)}</time> : <>–</>;
}

function JobDescription({ job }: { job: JobAd }) {
  const [detail, setDetail] = useState<{ text: string | null }>();
  const [error, setError] = useState("");

  useEffect(() => {
    const controller = new AbortController();
    fetch(`/api/gotland-jobs/${encodeURIComponent(job.id)}`, {
      signal: AbortSignal.any([controller.signal, AbortSignal.timeout(10000)]),
    }).then(async (response) => {
      if (response.status === 404) {
        if (!controller.signal.aborted) setError("Annonsen är inte längre tillgänglig här.");
        return;
      }
      if (!response.ok) throw new Error();
      const data: { text: string | null } = await response.json();
      if (!controller.signal.aborted) setDetail(data);
    }).catch(() => {
      if (!controller.signal.aborted) {
        setError("Kunde inte hämta annonstexten. Stäng och öppna annonsen för att försöka igen.");
      }
    });
    return () => controller.abort();
  }, [job.id]);

  return (
    <>
      {error ? <p role="alert">{error}</p> : !detail ? <p role="status">Hämtar annonstexten…</p> :
        <AdvertisementText text={detail.text} />}
    </>
  );
}

function AdvertisementText({ text }: { text: string | null }) {
  return <p className="job-description">{text?.trim() || "Annonsen saknar brödtext."}</p>;
}

function JobAdRow({ job, savedText, saved, busy, applicationId, cvId, onChangeSaved, onRegister, onShowApplication }: {
  job: JobAd;
  savedText?: string | null;
  saved: boolean;
  busy: boolean;
  applicationId?: number;
  cvId?: number;
  onChangeSaved: (job: JobAd, save: boolean) => void;
  onRegister: (job: JobAd) => void;
  onShowApplication: (id: number) => void;
}) {
  const [expanded, setExpanded] = useState(false);
  const panelId = `job-description-${job.id}`;
  const savedView = savedText !== undefined;
  const title = job.title || "Platsannons";
  return (
    <Fragment>
      <tr>
        <td>
          <button type="button" className="job-ad-toggle" aria-expanded={expanded}
            aria-controls={expanded ? panelId : undefined} onClick={() => setExpanded(!expanded)}>
            <span aria-hidden="true">{expanded ? "▾" : "▸"}</span> {title}
          </button>
        </td>
        <td>{job.employer || "–"}</td>
        <td>{job.occupationField || "–"}</td>
        <td><JobDate value={job.publicationDate} /></td>
        <td><JobDate value={job.applicationDeadline} /></td>
        <td><div className="row-actions job-ad-actions">
          {job.advertisementUrl && <a href={job.advertisementUrl} target="_blank" rel="noopener noreferrer"
            aria-label={`Öppna i Platsbanken: ${title}`}>Öppna i Platsbanken ↗</a>}
          {savedView && (applicationId !== undefined ? <>
            <span className="badge">Sökt</span>
            <button type="button" className="secondary" aria-label={`Visa ansökan: ${title}`}
              onClick={() => onShowApplication(applicationId)}>Visa ansökan</button>
          </> : <button type="button" className="secondary" disabled={busy}
            aria-label={`Registrera som sökt: ${title}`} onClick={() => onRegister(job)}>Registrera som sökt</button>)}
          <button type="button" className="secondary" disabled={busy || (!savedView && saved)}
            aria-label={`${savedView ? "Ta bort" : saved ? "Sparad" : "Spara"}: ${title}`}
            onClick={() => onChangeSaved(job, !savedView)}>{savedView ? "Ta bort" : saved ? "Sparad" : "Spara"}</button>
        </div></td>
      </tr>
      {expanded && <tr className="detail"><td id={panelId} colSpan={6}>
        {savedView ? <AdvertisementText text={savedText} /> : <JobDescription job={job} />}
        {savedView && <ScreeningDrafts key={cvId} url={`${savedApi}/${encodeURIComponent(job.id)}/screening`} cvId={cvId} />}
      </td></tr>}
    </Fragment>
  );
}

export function JobSearch({ documents, applicationIdsByAd, onRegister, onShowApplication }: {
  documents: ApplicationDocument[];
  applicationIdsByAd: ReadonlyMap<string, number>;
  onRegister: (job: JobAd) => void;
  onShowApplication: (id: number) => void;
}) {
  const [query, setQuery] = useState("");
  const [search, setSearch] = useState({ query: "" });
  const [employers, setEmployers] = useState<string[]>([]);
  const [occupations, setOccupations] = useState<string[]>([]);
  const [sort, setSort] = useState<Sort>("newest");
  const [result, setResult] = useState<SearchResult>();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(false);
  const [savedView, setSavedView] = useState(false);
  const [cvChoice, setCvChoice] = useState("");
  const cvs = documents.filter((document) => document.kind === "CV");
  const cvId = cvs.find((cv) => String(cv.id) === cvChoice)?.id ?? (!cvChoice && cvs.length === 1 ? cvs[0].id : undefined);
  const [savedJobs, setSavedJobs] = useState<SavedAdvertisement[]>();
  const [savedLoadError, setSavedLoadError] = useState(false);
  const [savedLoadAttempt, setSavedLoadAttempt] = useState(0);
  const [saving, setSaving] = useState(false);
  const [saveMessage, setSaveMessage] = useState("");
  const [saveError, setSaveError] = useState("");

  useEffect(() => {
    const controller = new AbortController();
    setLoading(true);
    setError(false);
    const params = new URLSearchParams({ q: search.query });
    fetch(`/api/gotland-jobs?${params}`, { signal: AbortSignal.any([controller.signal, AbortSignal.timeout(20000)]) })
      .then(async (response) => {
        if (!response.ok) throw new Error();
        const data: SearchResult = await response.json();
        if (!controller.signal.aborted) setResult(data);
      })
      .catch(() => { if (!controller.signal.aborted) setError(true); })
      .finally(() => { if (!controller.signal.aborted) setLoading(false); });
    return () => controller.abort();
  }, [search]);

  useEffect(() => {
    const controller = new AbortController();
    setSavedLoadError(false);
    fetch(savedApi, { signal: AbortSignal.any([controller.signal, AbortSignal.timeout(10000)]) })
      .then(async (response) => {
        if (!response.ok) throw new Error();
        const advertisements: SavedAdvertisement[] = await response.json();
        if (!controller.signal.aborted) setSavedJobs(advertisements);
      })
      .catch(() => { if (!controller.signal.aborted) setSavedLoadError(true); });
    return () => controller.abort();
  }, [savedLoadAttempt]);

  async function changeSaved(job: JobAd, save: boolean) {
    setSaving(true);
    setSaveMessage("");
    setSaveError("");
    try {
      const response = await fetch(`${savedApi}/${encodeURIComponent(job.id)}`, {
        method: save ? "PUT" : "DELETE",
        signal: AbortSignal.timeout(12000),
      });
      if (response.status === 404 && save) {
        setSaveError("Annonsen är inte längre tillgänglig i Platsbanken.");
        return;
      }
      if (!response.ok) throw new Error();
      if (save) {
        const advertisement: SavedAdvertisement = await response.json();
        setSavedJobs((current) => [advertisement, ...(current ?? []).filter((item) => item.id !== job.id)]);
      } else {
        setSavedJobs((current) => (current ?? []).filter((item) => item.id !== job.id));
      }
      setSaveMessage(save ? "Annonsen sparades." : "Annonsen togs bort från sparade annonser.");
    } catch {
      setSaveError(save ? "Kunde inte spara annonsen. Försök igen." : "Kunde inte ta bort annonsen. Försök igen.");
    } finally {
      setSaving(false);
    }
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const nextQuery = query.trim();
    if (nextQuery !== search.query) {
      setEmployers([]);
      setOccupations([]);
    }
    setSearch({ query: nextQuery });
  }

  const matchingJobs = result?.jobs ?? [];
  const employerChoices = getChoices(matchingJobs.map(employerName));
  const occupationChoices = getChoices(matchingJobs.map(occupationName), [itArea]);
  const jobs = matchingJobs
    .filter((job) => (!employers.length || employers.includes(choiceKey(employerName(job))))
      && (!occupations.length || occupations.includes(choiceKey(occupationName(job)))))
    .sort((a, b) => compareJobs(a, b, sort));
  const savedById = new Map(savedJobs?.map((job) => [job.id, job]));
  const visibleJobs = savedView ? (savedJobs ?? []) : !loading && !error ? jobs : [];

  return (
    <section aria-labelledby="job-search-heading">
      <h2 id="job-search-heading">{savedView ? "Sparade annonser" : "Lediga jobb"}</h2>
      <nav className="actions view-navigation job-ad-navigation" aria-label="Annonsvyer">
        <button type="button" className="secondary" aria-pressed={!savedView} onClick={() => setSavedView(false)}>Sökresultat</button>
        <button type="button" className="secondary" aria-pressed={savedView} onClick={() => setSavedView(true)}>Sparade annonser</button>
      </nav>
      {savedLoadError && <div className="actions">
        <p role="alert">Kunde inte läsa sparade annonser.</p>
        <button type="button" className="secondary" onClick={() => setSavedLoadAttempt((attempt) => attempt + 1)}>Försök igen</button>
      </div>}
      {saveError && <p role="alert">{saveError}</p>}
      <p role="status">{saveMessage}</p>
      {savedView && cvs.length > 0 && <label>CV för urvalsfrågor
        <select value={cvId ?? ""} onChange={(event) => setCvChoice(event.target.value)}>
          <option value="">Välj CV</option>
          {cvs.map((cv) => <option key={cv.id} value={cv.id}>{cv.title}</option>)}
        </select>
      </label>}
      {savedView ? (
        <p role="status">{savedLoadError ? "" : !savedJobs ? "Hämtar sparade annonser…" :
          savedJobs.length === 0 ? "Du har inga sparade annonser än." : ""}</p>
      ) : <>
        <form className="job-search-controls" onSubmit={submit}>
          <label>Sökord
            <input type="search" value={query} maxLength={100} onChange={(event) => setQuery(event.target.value)} />
          </label>
          <button type="submit" disabled={loading}>Sök</button>
          <label>Sortera
            <select value={sort} onChange={(event) => setSort(event.target.value as Sort)}>
              <option value="newest">Senast publicerade först</option>
              <option value="oldest">Äldst publicerade först</option>
              <option value="deadline-first">Tidigast sista ansökningsdag först</option>
              <option value="deadline-last">Senast sista ansökningsdag först</option>
            </select>
          </label>
        </form>
        {!loading && !error && matchingJobs.length > 0 && (
          <div className="job-filters">
            <JobFilter name="Arbetsgivare" choices={employerChoices} selected={employers} onChange={setEmployers} />
            <JobFilter name="Yrkesområde" choices={occupationChoices} selected={occupations} onChange={setOccupations}
              otherAreas={occupationChoices.filter(({ key }) => key !== itKey).map(({ key }) => key)} />
          </div>
        )}
        <p role="status">{loading ? "Hämtar annonser från Platsbanken…" : error ? "" :
          jobs.length === 0 ? "Inga annonser matchar sökningen." : `${jobs.length} ${jobs.length === 1 ? "annons" : "annonser"}`}</p>
        {error && <p role="alert">Kunde inte hämta annonser. Försök igen med Sök.</p>}
        {!loading && !error && result?.truncated && <p>Resultatet är begränsat. Ange ett sökord för att göra en smalare sökning.</p>}
      </>}
      {visibleJobs.length > 0 && (
        <div className="table-scroll" tabIndex={0} role="region" aria-labelledby="job-search-heading">
          <table>
            <thead><tr>
              <th scope="col">Annons</th><th scope="col">Arbetsgivare</th><th scope="col">Yrkesområde</th>
              <th scope="col">Publicerad</th><th scope="col">Sista ansökningsdag</th><th scope="col">Åtgärder</th>
            </tr></thead>
            <tbody>
              {visibleJobs.map((job) => <JobAdRow key={`${savedView}-${job.id}`} job={job} cvId={cvId}
                savedText={savedView ? savedById.get(job.id)?.text ?? null : undefined}
                saved={savedById.has(job.id)} busy={!savedJobs || saving} onChangeSaved={changeSaved}
                applicationId={applicationIdsByAd.get(job.id)} onRegister={onRegister} onShowApplication={onShowApplication} />)}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}
