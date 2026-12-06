import { Fragment, useEffect, useRef, useState, type Dispatch, type FormEvent, type SetStateAction } from "react";
import { createRoot } from "react-dom/client";
import { JobSearch, type JobAd } from "./JobSearch";
import { ApplicationNotes, ApplicationNotesField } from "./ApplicationNotes";
import { documentApi, DocumentLibrary, DocumentSelect, documentUrl, type ApplicationDocument } from "./ApplicationDocuments";
import { ChatGptMatching } from "./ChatGptMatching";
import { JobMail } from "./JobMail";
import { DistanceJobs } from "./DistanceJobs";
import { ExperienceProfile } from "./ExperienceProfile";
import { ScreeningReview } from "./ScreeningReview";
import { AutomationSettings } from "./AutomationSettings";
import "./style.css";

const statuses = {
  APPLIED: "Ansökt",
  REJECTED: "Avslag",
  INTERVIEW: "Intervju",
  IN_PROGRESS: "Pågående",
};
type Status = keyof typeof statuses;
const statusOptions = Object.keys(statuses) as Status[];
const monthFormat = new Intl.DateTimeFormat("sv-SE", { month: "long", year: "numeric", timeZone: "UTC" });
type Application = {
  id: number;
  title: string;
  employer: string;
  location: string;
  advertisementUrl: string;
  appliedOn: string;
  notes: string;
  status: Status;
  referenceNumber: string;
  jobSearchId: string | null;
  cvId: number | null;
  coverLetterId: number | null;
};
type StatusChange = { id: number; status: Status; changedOn: string; originalChangedOn: string | null };
type ApplicationPrefill = Partial<Pick<Application, "title" | "employer" | "location" | "advertisementUrl">>;
type DocumentChoices = { cvId?: number; coverLetterId?: number };
type Registration = DocumentChoices & { sourceId?: string; prefill?: ApplicationPrefill };

const api = "/api/applications";

function today() {
  const now = new Date();
  return new Date(now.getTime() - now.getTimezoneOffset() * 60_000).toISOString().slice(0, 10);
}

function StatusBadge({ status }: { status: Status }) {
  return <span className="badge" data-status={status}>{statuses[status]}</span>;
}

function ApplicationForm({ job, registration, documents, loading, onSave, onCancel }: {
  job?: Application;
  registration?: Registration;
  documents: ApplicationDocument[];
  loading: boolean;
  onSave: (saved: Application, addedLetter: boolean) => void;
  onCancel: () => void;
}) {
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState("");
  const [hasPastedLetter, setHasPastedLetter] = useState(false);
  const titleInput = useRef<HTMLInputElement>(null);
  const prefill = registration?.prefill;

  useEffect(() => {
    if (prefill) titleInput.current?.focus();
  }, [prefill]);

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const { cvId, coverLetterId, coverLetterText, ...fields } = Object.fromEntries(new FormData(event.currentTarget));
    const pastedLetter = typeof coverLetterText === "string" && coverLetterText.trim();
    const body = JSON.stringify({
      ...fields, jobSearchId: registration?.sourceId,
      cvId: cvId ? Number(cvId) : null,
      coverLetterId: !pastedLetter && coverLetterId ? Number(coverLetterId) : null,
      coverLetterText: pastedLetter || undefined,
    });
    setSaving(true);
    setError("");
    try {
      const response = await fetch(job ? `${api}/${job.id}` : api, {
        method: job ? "PUT" : "POST",
        headers: { "Content-Type": "application/json" },
        body,
      });
      if (!response.ok) {
        if (response.status === 409) {
          setError("Det finns redan en ansökan för den här annonsen. Dina uppgifter finns kvar i formuläret.");
        } else {
          setError(response.status === 400
            ? "Kontrollera uppgifterna, särskilt datum och annonslänk."
            : "Det gick inte att spara. Dina uppgifter finns kvar i formuläret.");
        }
        return;
      }
      onSave(await response.json(), Boolean(pastedLetter));
    } catch {
      setError("Det gick inte att kontakta servern. Dina uppgifter finns kvar i formuläret.");
    } finally {
      setSaving(false);
    }
  }

  return (
    <form onSubmit={save} className="application-form">
      <fieldset disabled={saving}>
        <label>Jobbtitel<input ref={titleInput} name="title" defaultValue={job?.title ?? prefill?.title} required maxLength={200} /></label>
        <label>Arbetsgivare<input name="employer" defaultValue={job?.employer ?? prefill?.employer} required maxLength={200} /></label>
        <label>Plats <span>(valfri)</span><input name="location" defaultValue={job?.location ?? prefill?.location} maxLength={200} placeholder="T.ex. Visby" /></label>
        <label>Ansökningsdatum<input type="date" name="appliedOn" defaultValue={job?.appliedOn ?? today()} max={today()} required /></label>
        {job && (
          <label>Status<select name="status" defaultValue={job.status}>
            {Object.entries(statuses).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
          </select></label>
        )}
        <label>Referensnummer <span>(valfritt)</span><input name="referenceNumber" defaultValue={job?.referenceNumber} maxLength={120} placeholder="T.ex. 2025/735" /></label>
        <label>Annonslänk <span>(valfri)</span><input type="url" name="advertisementUrl" defaultValue={job?.advertisementUrl ?? prefill?.advertisementUrl} maxLength={2048} /></label>
        <DocumentSelect documents={documents} kind="CV" name="cvId" selected={job?.cvId ?? registration?.cvId} />
        <DocumentSelect documents={documents} kind="COVER_LETTER" name="coverLetterId"
          selected={job?.coverLetterId ?? registration?.coverLetterId} disabled={hasPastedLetter} />
        <details className="wide filters">
          <summary>{hasPastedLetter ? "Inklistrat personligt brev" : "Klistra in personligt brev"}</summary>
          <label>Brevtext<textarea name="coverLetterText" rows={6} maxLength={20000}
            onChange={(event) => setHasPastedLetter(Boolean(event.target.value.trim()))} /></label>
          <p className="count">Texten sparas som ett nytt brev i dokumentbiblioteket och kopplas till ansökan.</p>
        </details>
        <ApplicationNotesField notes={job?.notes} />
        <div className="actions wide">
          <button disabled={loading}>{saving ? "Sparar…" : job ? "Spara ändringar" : "Spara ansökan"}</button>
          <button type="button" className="secondary" onClick={onCancel}>Avbryt</button>
        </div>
      </fieldset>
      {error && <p role="alert">{error}</p>}
    </form>
  );
}

function History({ id }: { id: number }) {
  const [changes, setChanges] = useState<StatusChange[]>();
  const [error, setError] = useState(false);

  useEffect(() => {
    let active = true;
    fetch(`${api}/${id}/history`, { signal: AbortSignal.timeout(8000) })
      .then(async (response) => {
        if (!response.ok) throw new Error();
        const history = await response.json();
        if (active) setChanges(history);
      })
      .catch(() => { if (active) setError(true); });
    return () => { active = false; };
  }, [id]);

  if (error) return <p role="alert">Kunde inte läsa historiken. Stäng och öppna den igen för att försöka på nytt.</p>;
  if (!changes) return <p role="status">Läser historiken…</p>;
  return (
    <ol className="history">
      {changes.map((change) => (
        <li key={change.id}><StatusBadge status={change.status} /> <time dateTime={change.changedOn}>{change.changedOn}</time>{change.originalChangedOn && <span> (rättat från {change.originalChangedOn})</span>}</li>
      ))}
    </ol>
  );
}

function Applications({
  applications, setApplications, registration, setRegistration, requestedApplicationId, setRequestedApplicationId,
  documents, onDocumentsChanged,
}: {
  applications: Application[];
  setApplications: Dispatch<SetStateAction<Application[]>>;
  registration?: Registration;
  setRegistration: Dispatch<SetStateAction<Registration | undefined>>;
  requestedApplicationId?: number;
  setRequestedApplicationId: Dispatch<SetStateAction<number | undefined>>;
  documents: ApplicationDocument[];
  onDocumentsChanged: () => void;
}) {
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState(false);
  const [panel, setPanel] = useState<{ id: number; mode: "edit" | "history" }>();
  const [message, setMessage] = useState("");
  const [hiddenStatuses, setHiddenStatuses] = useState<Status[]>([]);
  const [openMonths, setOpenMonths] = useState<Record<string, boolean>>({});
  const historyHeading = useRef<HTMLHeadingElement>(null);
  const requestedApplication = applications.find((job) => job.id === requestedApplicationId);

  useEffect(() => {
    if (!requestedApplication) return;
    const month = requestedApplication.appliedOn.slice(0, 7);
    setOpenMonths((current) => ({ ...current, [month]: true }));
    setHiddenStatuses((current) => current.filter((status) => status !== requestedApplication.status));
    setPanel({ id: requestedApplication.id, mode: "history" });
  }, [requestedApplication]);

  useEffect(() => {
    if (!requestedApplication || panel?.id !== requestedApplication.id || panel.mode !== "history") return;
    if (!openMonths[requestedApplication.appliedOn.slice(0, 7)] || hiddenStatuses.includes(requestedApplication.status)) return;
    historyHeading.current?.focus();
    setRequestedApplicationId(undefined);
  }, [requestedApplication, panel, openMonths, hiddenStatuses, setRequestedApplicationId]);

  const byMonth = new Map<string, Application[]>();
  for (const job of applications) {
    if (hiddenStatuses.includes(job.status)) continue;
    const month = job.appliedOn.slice(0, 7);
    const group = byMonth.get(month) ?? [];
    group.push(job);
    byMonth.set(month, group);
  }
  const months = [...byMonth.entries()];

  function closeRegistration() {
    setRegistration((current) => current === registration ? undefined : current);
  }

  function loadApplications() {
    setLoading(true);
    setLoadError(false);
    fetch(api, { signal: AbortSignal.timeout(8000) })
      .then(async (response) => {
        if (!response.ok) throw new Error();
        setApplications(await response.json());
      })
      .catch(() => setLoadError(true))
      .finally(() => setLoading(false));
  }

  useEffect(loadApplications, []);

  function saved(job: Application, created: boolean, addedLetter: boolean) {
    setApplications((current) => [job, ...current.filter((item) => item.id !== job.id)].sort(
      (a, b) => b.appliedOn.localeCompare(a.appliedOn) || b.id - a.id,
    ));
    if (created) {
      closeRegistration();
      setOpenMonths((current) => ({ ...current, [job.appliedOn.slice(0, 7)]: true }));
    }
    else setPanel((current) => current?.id === job.id && current.mode === "edit" ? undefined : current);
    if (addedLetter) onDocumentsChanged();
    setMessage(created ? "Ansökan sparad." : "Ändringarna sparades.");
  }

  function toggle(id: number, mode: "edit" | "history") {
    setPanel((current) => current?.id === id && current.mode === mode ? undefined : { id, mode });
  }

  return (
      <section aria-labelledby="list-heading">
        <div className="section-heading">
          <h2 id="list-heading">Sökta jobb {applications.length > 0 && <span className="count">{applications.length}</span>}</h2>
          <button type="button" aria-expanded={!!registration} onClick={() => setRegistration(registration ? undefined : {})}>
            {registration ? "Stäng formuläret" : "+ Registrera ansökan"}
          </button>
        </div>
        {registration && (
          <div className="register-panel">
            <ApplicationForm key={JSON.stringify(registration)}
              registration={registration} documents={documents} loading={loading}
              onSave={(job, addedLetter) => saved(job, true, addedLetter)} onCancel={closeRegistration} />
          </div>
        )}
        <JobMail applications={applications} onChange={loadApplications} />
        <p role="status">{message}</p>
        {loading && <p>Läser ansökningar…</p>}
        {loadError && (
          <div>
            <p role="alert">Kunde inte läsa ansökningarna. Kontrollera att Spring Boot och PostgreSQL körs.</p>
            <button type="button" className="secondary" onClick={loadApplications}>Försök läsa igen</button>
          </div>
        )}
        {!loading && !loadError && applications.length === 0 && <p>Inga ansökningar registrerade än.</p>}
        {applications.length > 0 && (
          <details className="filters">
            <summary>Statusfilter{hiddenStatuses.length > 0 && ` · ${hiddenStatuses.length} dolda`}</summary>
            <fieldset>
              <legend className="sr-only">Visa ansökningar med status</legend>
              {statusOptions.map((status) => (
                <label key={status}>
                  <input type="checkbox" checked={!hiddenStatuses.includes(status)}
                    onChange={(event) => {
                      const show = event.currentTarget.checked;
                      setHiddenStatuses((current) => show ? current.filter((item) => item !== status) : [...current, status]);
                    }} />
                  {statuses[status]}
                </label>
              ))}
              {hiddenStatuses.length > 0 && <button type="button" className="secondary" onClick={() => setHiddenStatuses([])}>Visa alla</button>}
            </fieldset>
          </details>
        )}
        {applications.length > 0 && months.length === 0 && <p>Inga ansökningar matchar valda statusar.</p>}
        {months.map(([month, jobs], index) => {
          const open = openMonths[month] ?? index === 0;
          return (
            <div className="month-group" key={month}>
              <h3>
                <button id={`month-${month}`} type="button" className="month-toggle" aria-expanded={open}
                  aria-controls={`jobs-${month}`} onClick={() => setOpenMonths((current) => ({ ...current, [month]: !open }))}>
                  <span aria-hidden="true">{open ? "▾" : "▸"}</span>
                  <span>{monthFormat.format(new Date(`${month}-01T00:00:00Z`))}</span>
                  <span className="count">{jobs.length}</span>
                </button>
              </h3>
              <div id={`jobs-${month}`} hidden={!open}>
                <div className="table-scroll" tabIndex={0} role="region" aria-labelledby={`month-${month}`}>
                  <table>
                    <thead><tr>
                      <th scope="col">Jobbtitel</th><th scope="col">Arbetsgivare</th><th scope="col">Plats</th>
                      <th scope="col">Ref#</th><th scope="col">Sökt</th><th scope="col">Status</th><th scope="col">Åtgärder</th>
                    </tr></thead>
                    <tbody>
                      {jobs.map((job) => {
                        const active = panel?.id === job.id ? panel.mode : undefined;
                        return (
                          <Fragment key={job.id}>
                            <tr>
                              <td>
                                <strong>{job.title}</strong>
                                {job.advertisementUrl && <div><a href={job.advertisementUrl} target="_blank" rel="noopener noreferrer" aria-label="Öppna annonsen i ny flik">Öppna annonsen ↗</a></div>}
                                {job.notes && <ApplicationNotes notes={job.notes} />}
                                {([["CV", job.cvId], ["Brev", job.coverLetterId]] as const).map(([label, id]) => id != null &&
                                  <div key={label}>{label}: <a href={documentUrl(id)}>
                                    {documents.find((document) => document.id === id)?.title ?? `Dokument #${id}`}
                                  </a></div>)}
                              </td>
                              <td>{job.employer}</td>
                              <td>{job.location || "–"}</td>
                              <td>{job.referenceNumber || "–"}</td>
                              <td><time dateTime={job.appliedOn}>{job.appliedOn}</time></td>
                              <td><StatusBadge status={job.status} /></td>
                              <td><div className="row-actions">
                                <button type="button" className="secondary" aria-expanded={active === "edit"} onClick={() => toggle(job.id, "edit")}>Ändra</button>
                                <button type="button" className="secondary" aria-expanded={active === "history"} onClick={() => toggle(job.id, "history")}>Historik</button>
                              </div></td>
                            </tr>
                            {active && <tr className="detail"><td colSpan={7}>
                              <h3 tabIndex={active === "history" ? -1 : undefined}
                                ref={active === "history" ? historyHeading : undefined}>
                                {active === "edit" ? "Ändra ansökan" : "Statushistorik"}: {job.title}
                              </h3>
                              {active === "edit"
                                ? <ApplicationForm job={job} documents={documents} loading={loading}
                                    onSave={(updated, addedLetter) => saved(updated, false, addedLetter)} onCancel={() => setPanel(undefined)} />
                                : <History id={job.id} />}
                            </td></tr>}
                          </Fragment>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              </div>
            </div>
          );
        })}
      </section>
  );
}

function App() {
  const [view, setView] = useState<"applications" | "search" | "distance" | "materials" | "experience" | "screening" | "settings">("applications");
  const [searchOpened, setSearchOpened] = useState(false);
  const [distanceOpened, setDistanceOpened] = useState(false);
  const [materialsOpened, setMaterialsOpened] = useState(false);
  const [registration, setRegistration] = useState<Registration>();
  const [applications, setApplications] = useState<Application[]>([]);
  const [requestedApplicationId, setRequestedApplicationId] = useState<number>();
  const [documents, setDocuments] = useState<ApplicationDocument[]>([]);
  const [documentsLoadFailed, setDocumentsLoadFailed] = useState(false);

  function loadDocuments() {
    setDocumentsLoadFailed(false);
    fetch(documentApi, { signal: AbortSignal.timeout(8000) })
      .then(async (response) => {
        if (!response.ok) throw new Error();
        const result: ApplicationDocument[] = await response.json();
        setDocuments((current) => [...current.filter(({ id }) => !result.some((item) => item.id === id)), ...result]);
      })
      .catch(() => setDocumentsLoadFailed(true));
  }

  useEffect(loadDocuments, []);

  function addDocument(document: ApplicationDocument) {
    setDocuments((current) => [document, ...current]);
  }
  const applicationIdsByAd = new Map<string, number>();
  for (const application of applications) {
    if (application.jobSearchId) applicationIdsByAd.set(application.jobSearchId, application.id);
  }

  function showApplication(id: number) {
    setRequestedApplicationId(id);
    setView("applications");
  }

  function registerAdvertisement(advertisement: JobAd, choices?: DocumentChoices) {
    setRegistration({
      ...choices,
      sourceId: advertisement.id,
      prefill: {
        title: advertisement.title?.slice(0, 200),
        employer: advertisement.employer?.slice(0, 200),
        location: "Gotland",
        advertisementUrl: advertisement.advertisementUrl && advertisement.advertisementUrl.length <= 2048
          ? advertisement.advertisementUrl : undefined,
      },
    });
    setView("applications");
  }

  return (
    <main>
      <header>
        <p className="eyebrow">Jobbkompassen</p>
        <h1>{{ applications: "Mina ansökningar", search: "Sök jobb på Gotland",
          distance: "Distansjobb", materials: "CV och personliga brev", experience: "Erfarenhetsprofil",
          screening: "Urvalssvar", settings: "Inställningar" }[view]}</h1>
        <nav className="actions view-navigation" aria-label="Vyer">
          <button type="button" className="secondary" aria-pressed={view === "applications"} onClick={() => setView("applications")}>Mina ansökningar</button>
          <button type="button" className="secondary" aria-pressed={view === "search"} onClick={() => {
            setSearchOpened(true);
            setView("search");
          }}>Sök jobb</button>
          <button type="button" className="secondary" aria-pressed={view === "distance"} onClick={() => {
            setDistanceOpened(true);
            setView("distance");
          }}>Distansjobb</button>
          <button type="button" className="secondary" aria-pressed={view === "materials"} onClick={() => {
            setMaterialsOpened(true);
            setView("materials");
          }}>CV och brev</button>
          <button type="button" className="secondary" aria-pressed={view === "experience"}
            onClick={() => setView("experience")}>Erfarenhetsprofil</button>
          <button type="button" className="secondary" aria-pressed={view === "screening"}
            onClick={() => setView("screening")}>Urvalssvar</button>
          <button type="button" className="secondary" aria-pressed={view === "settings"}
            onClick={() => setView("settings")}>Inställningar</button>
        </nav>
      </header>
      <div hidden={view !== "applications"}><Applications applications={applications} setApplications={setApplications}
        documents={documents} onDocumentsChanged={loadDocuments}
        registration={registration} setRegistration={setRegistration}
        requestedApplicationId={requestedApplicationId} setRequestedApplicationId={setRequestedApplicationId} /></div>
      {searchOpened && <div hidden={view !== "search"}><JobSearch documents={documents} onRegister={registerAdvertisement}
        applicationIdsByAd={applicationIdsByAd} onShowApplication={showApplication} /></div>}
      {distanceOpened && <div hidden={view !== "distance"}>
        <DistanceJobs documents={documents} active={view === "distance"} />
      </div>}
      {view === "experience" && <ExperienceProfile />}
      {view === "screening" && <ScreeningReview documents={documents} />}
      {view === "settings" && <AutomationSettings />}
      {materialsOpened && <div hidden={view !== "materials"}>
        <DocumentLibrary documents={documents} loadFailed={documentsLoadFailed} onReload={loadDocuments} onAdded={addDocument} />
        <ChatGptMatching documents={documents} active={view === "materials"} onDocumentAdded={addDocument}
          onRegister={(target, choices) => {
            const existing = target.ad ? applicationIdsByAd.get(target.ad.id) : undefined;
            if (existing !== undefined) showApplication(existing);
            else if (target.ad) registerAdvertisement(target.ad, choices);
            else {
              setRegistration({ ...choices, prefill: {
                advertisementUrl: target.url ?? undefined,
                title: target.title === "Egen annonslänk" ? undefined : target.title,
              } });
              setView("applications");
            }
          }} />
      </div>}
    </main>
  );
}

createRoot(document.getElementById("root")!).render(<App />);
