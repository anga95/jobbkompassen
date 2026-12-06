import { useEffect, useState } from "react";
import { waitForMatch } from "./ChatGptMatching";
import type { ApplicationDocument } from "./ApplicationDocuments";
import { ScreeningDrafts, type SavedAnswer } from "./ScreeningDrafts";

type JobKey = { source: "distance-jobs" | "saved-advertisements"; id: string };
type Job = { key: JobKey; title: string; employer: string | null };
type Progress = { running: boolean; total: number; completed: { key: JobKey; title: string; status: keyof typeof statuses }[] };
type Change = { key: JobKey; revision: string; number: number; edit: SavedAnswer };
type Preview = { change: Change; title: string | null; question: string | null; before: SavedAnswer | null;
  after: SavedAnswer | null; error: string | null };
const batchApi = "/api/screening-batch";
const reviewApi = "/api/screening-review";
const statuses = {
  saved: "Utkast sparat",
  exists: "Utkast finns redan",
  no_questions: "Formuläret kunde inte läsas automatiskt",
  failed: "Bearbetningen misslyckades",
  reconnect: "Anslut ChatGPT igen under CV och brev",
  limit: "Användningsgränsen för ChatGPT nåddes",
  pending: "Väntar på en ny körning",
};

function ref(key: JobKey) { return `${key.source}/${key.id}`; }

function post(url: string, body: unknown) {
  return fetch(url, { method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body), signal: AbortSignal.timeout(30000) });
}

function display(answer: SavedAnswer | null) {
  return answer?.answer || answer?.choices.join(" · ") || "Inget svar";
}

export function ScreeningReview({ documents }: { documents: ApplicationDocument[] }) {
  const cvs = documents.filter(document => document.kind === "CV");
  const [choice, setChoice] = useState(() => localStorage.getItem("jobbkompassen-screening-cv") ?? "");
  const cvId = cvs.find(cv => String(cv.id) === choice)?.id ?? (cvs.length === 1 ? cvs[0].id : undefined);
  const [jobs, setJobs] = useState<Job[]>();
  const [selected, setSelected] = useState<string[]>([]);
  const [progress, setProgress] = useState<Progress>();
  const [reload, setReload] = useState(0);
  const [refreshAnswers, setRefreshAnswers] = useState(0);
  const [busy, setBusy] = useState("");
  const [error, setError] = useState("");
  const [message, setMessage] = useState("");
  const [includeAd, setIncludeAd] = useState(true);
  const [includeCv, setIncludeCv] = useState(false);
  const [includeFacts, setIncludeFacts] = useState(false);
  const [onlyUnresolved, setOnlyUnresolved] = useState(false);
  const [preview, setPreview] = useState<Preview[]>();
  const [accepted, setAccepted] = useState<number[]>([]);
  const [connected, setConnected] = useState(false);
  const chosen = (jobs ?? []).filter(job => selected.includes(ref(job.key))).map(job => job.key);

  useEffect(() => {
    const controller = new AbortController();
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(12000)]);
    async function load() {
      try {
        const responses = await Promise.all([
          fetch("/api/distance-jobs", { signal }), fetch("/api/saved-advertisements", { signal }),
        ]);
        if (responses.some(response => !response.ok)) throw new Error();
        const [distance, saved] = await Promise.all(responses.map(response => response.json())) as [
          { rankingConfigured: boolean; jobs: { id: string; saved: boolean; ad: { title: string; employer: string } }[] },
          { id: string; title: string | null; employer: string | null }[],
        ];
        setConnected(distance.rankingConfigured);
        setJobs([
          ...distance.jobs.filter(job => job.saved).map(({ id, ad }): Job => ({
            key: { source: "distance-jobs", id }, title: ad.title, employer: ad.employer,
          })),
          ...saved.map(({ id, title, employer }): Job => ({
            key: { source: "saved-advertisements", id }, title: title ?? "Platsannons", employer,
          })),
        ]);
      } catch {
        if (!controller.signal.aborted) setError("De sparade annonserna kunde inte hämtas.");
      }
    }
    void load();
    return () => controller.abort();
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    let timer: number | undefined;
    async function poll() {
      try {
        const response = await fetch(batchApi, { signal: AbortSignal.any([controller.signal, AbortSignal.timeout(6000)]) });
        if (!response.ok) throw new Error();
        const state: Progress = await response.json();
        if (!controller.signal.aborted) setProgress(state);
        if (state.running) timer = window.setTimeout(poll, 2500);
      } catch {
        if (!controller.signal.aborted) timer = window.setTimeout(poll, 5000);
      }
    }
    void poll();
    return () => { controller.abort(); window.clearTimeout(timer); };
  }, [reload]);

  async function perform(label: string, failure: string, action: () => Promise<void>) {
    setBusy(label);
    setError("");
    setMessage("");
    try {
      await action();
    } catch {
      setError(failure);
    } finally {
      setBusy("");
    }
  }

  async function start() {
    const response = await post(batchApi, { cvId, jobs: chosen });
    if (response.status === 409) {
      setError("En ChatGPT-körning pågår redan.");
      setReload(value => value + 1);
      return;
    }
    if (response.status === 401) {
      setError("Anslut ChatGPT under CV och brev för att fortsätta.");
      return;
    }
    if (!response.ok) throw new Error();
    setProgress(await response.json());
    setReload(value => value + 1);
  }

  async function exportFile() {
    const response = await post(`${reviewApi}/export`, { jobs: chosen, includeAd, includeCv, includeFacts, onlyUnresolved });
    if (response.status === 422) {
      setError("De valda annonserna har inga sparade svar för den här exporten.");
      return;
    }
    if (!response.ok) throw new Error();
    const data: { jobs: unknown[]; omitted: string[] } = await response.json();
    const file = URL.createObjectURL(new Blob([JSON.stringify(data, null, 2)], { type: "application/json" }));
    const anchor = document.createElement("a");
    anchor.href = file;
    anchor.download = "jobbkompassen-urvalssvar.json";
    anchor.click();
    window.setTimeout(() => URL.revokeObjectURL(file), 1000);
    setMessage(`Exporten innehåller ${data.jobs.length} annonser.${data.omitted.length ?
      ` Utelämnade: ${data.omitted.join(", ")}.` : ""}`);
  }

  async function loadReview(file: File) {
    setPreview(undefined);
    setAccepted([]);
    if (file.size > 2 * 1024 * 1024) {
      setError("Granskningsfilen får vara högst 2 MB.");
      return;
    }
    const data = JSON.parse((await file.text()).replace(/^\uFEFF/, ""));
    await previewReview(data);
  }

  async function previewReview(data: unknown) {
    setPreview(undefined);
    setAccepted([]);
    const response = await post(`${reviewApi}/preview`, data);
    if (!response.ok) throw new Error();
    setPreview(await response.json());
  }

  async function reviewWithChatGpt() {
    setPreview(undefined);
    setAccepted([]);
    const response = await post("/api/chatgpt/screening-reviews", { jobs: chosen, includeAd, includeCv, includeFacts, onlyUnresolved });
    if (response.status === 401) {
      setError("Anslut ChatGPT under CV och brev för att fortsätta.");
      return;
    }
    if (response.status === 422) {
      setError("De valda annonserna har inga sparade svar som matchar urvalet.");
      return;
    }
    if (response.status === 409) {
      setError("En ChatGPT-körning pågår redan.");
      return;
    }
    if (!response.ok) throw new Error();
    const { id }: { id: string } = await response.json();
    const result = await waitForMatch(id, 30 * 60 * 1000);
    if (result.status === "limit") {
      setError("ChatGPT:s användningsgräns nåddes. Hittills sparade förslag finns i svarshistoriken.");
    } else if (result.status === "reconnect") {
      setError("Anslut ChatGPT igen under CV och brev.");
    } else if (result.status === "done" && result.text) {
      const review = JSON.parse(result.text);
      if (review.changes.length) {
        await previewReview(review);
      } else {
        setMessage("ChatGPT föreslog inga ändringar.");
      }
    } else {
      throw new Error();
    }
  }

  async function applyReview() {
    const changes = preview?.filter((item, index) => !item.error && accepted.includes(index)).map(item => item.change);
    const response = await post(`${reviewApi}/apply`, { format: "jobbkompassen-review-v1", changes });
    if (response.status === 409) {
      setError("Ett utkast har ändrats sedan exporten. Exportera de berörda annonserna igen.");
      return;
    }
    if (!response.ok) throw new Error();
    setPreview(undefined);
    setAccepted([]);
    setRefreshAnswers(value => value + 1);
    setMessage(`${changes?.length ?? 0} rättelser sparades på annonserna.`);
  }

  const running = !!progress?.running;
  const ready = chosen.length > 0 && chosen.length <= 30;
  return <section aria-label="Urvalssvar för sparade annonser">
    {error && <p className="error" role="alert">{error}</p>}
    {message && <p role="status">{message}</p>}
    {busy && <p role="status">{busy}</p>}
    <label>CV för svarsförslag
      <select value={cvId ?? ""} onChange={event => {
        setChoice(event.target.value);
        localStorage.setItem("jobbkompassen-screening-cv", event.target.value);
      }}>
        <option value="">Välj CV</option>
        {cvs.map(cv => <option key={cv.id} value={cv.id}>{cv.title}</option>)}
      </select>
    </label>
    {jobs && !connected && <p>Anslut ChatGPT under CV och brev för att använda AI här.</p>}
    {!jobs && !error && <p role="status">Hämtar sparade annonser…</p>}
    {jobs?.length === 0 && <p>Du har inga sparade annonser.</p>}
    {!!jobs?.length && <div className="actions">
      <button type="button" className="secondary" onClick={() => setSelected(jobs.slice(0, 30).map(job => ref(job.key)))}>
        {jobs.length > 30 ? "Markera de första 30" : "Markera alla"}
      </button>
      <button type="button" className="secondary" onClick={() => setSelected([])}>Avmarkera alla</button>
      <button type="button" disabled={!ready || !cvId || !connected || !!busy || running}
        onClick={() => void perform("Startar ChatGPT…", "Körningen kunde inte startas. Kontrollera valt CV.", start)}>
        Förbered valda med ChatGPT
      </button>
      <span className="count">{chosen.length} valda</span>
    </div>}
    {!!jobs?.length && <p className="count">När du förbereder svar skickas valt CV, frågor, annonstext och relevanta uppgifter från erfarenhetsprofilen till ChatGPT.</p>}
    {!!progress?.total && <p role="status">{running ? "ChatGPT bearbetar valda annonser" : "Körningen är klar"} ·
      {" "}{progress.completed.length} av {progress.total} behandlade</p>}
    <ul className="distance-list">
      {jobs?.map(job => {
        const id = ref(job.key);
        const status = progress?.completed.find(item => ref(item.key) === id)?.status;
        return <li key={id}>
          <label className="match-checkbox">
            <input type="checkbox" checked={selected.includes(id)} onChange={event => {
              const checked = event.target.checked;
              setSelected(values => checked ? [...values, id] : values.filter(value => value !== id));
            }} /> {job.title}{job.employer ? ` · ${job.employer}` : ""}
          </label>
          {status && <p className="count">{statuses[status]}</p>}
          <ScreeningDrafts key={`${cvId}/${status === "saved"}/${refreshAnswers}`}
            url={`/api/${job.key.source}/${encodeURIComponent(job.key.id)}/screening`} cvId={cvId} configured={connected}
            onReview={changes => void perform("Läser sparade förslag…", "Kunde inte öppna rättelserna.",
              () => previewReview({ format: "jobbkompassen-review-v1", changes }))} />
        </li>;
      })}
    </ul>
    <details className="screening-inputs screening-answers">
      <summary>Granska svar på valda annonser</summary>
      <p>Välj vilket underlag ChatGPT får med. Du granskar och godkänner rättelserna här.</p>
      <label className="match-checkbox"><input type="checkbox" checked={includeAd}
        onChange={event => setIncludeAd(event.target.checked)} /> Ta med annonstext</label>
      <label className="match-checkbox"><input type="checkbox" checked={includeCv}
        onChange={event => setIncludeCv(event.target.checked)} /> Ta med CV-text</label>
      <label className="match-checkbox"><input type="checkbox" checked={includeFacts}
        onChange={event => setIncludeFacts(event.target.checked)} /> Ta med erfarenhetsprofil och kompletteringar</label>
      <label className="match-checkbox"><input type="checkbox" checked={onlyUnresolved}
        onChange={event => setOnlyUnresolved(event.target.checked)} /> Bara frågor som saknar svar</label>
      <div className="actions">
        <button type="button" disabled={!ready || !connected || !!busy || running}
          onClick={() => void perform("ChatGPT granskar svar…", "Granskningen kunde inte slutföras. Sparade förslag finns i svarshistoriken.", reviewWithChatGpt)}>
          Granska med ChatGPT
        </button>
        <button type="button" className="secondary" disabled={!ready || !!busy}
          onClick={() => void perform("Förbereder filen…", "Exporten kunde inte skapas.", exportFile)}>Ladda ner JSON</button>
      </div>
    </details>
    <details className="screening-inputs screening-answers" open={preview ? true : undefined}>
      <summary>Granska rättelser eller importera JSON</summary>
      <label>JSON-fil från ChatGPT
        <input type="file" accept=".json,application/json" disabled={!!busy} onChange={event => {
          const file = event.target.files?.[0];
          event.target.value = "";
          if (file) void perform("Kontrollerar rättelser…", "Filen kunde inte läsas. Välj en JSON-fil enligt exportens mall.",
            () => loadReview(file));
        }} />
      </label>
      {preview && <>
        <div className="actions">
          <button type="button" className="secondary" disabled={!!busy} onClick={() =>
            setAccepted(preview.flatMap((item, index) => item.error ? [] : [index]))}>Markera alla giltiga</button>
          <button type="button" disabled={!accepted.length || !!busy} onClick={() =>
            void perform("Sparar rättelser…", "Rättelserna kunde inte sparas.", applyReview)}>
            Spara markerade ({accepted.length})
          </button>
        </div>
        {preview.map((item, index) => <article className="screening-answer" key={index}>
          {item.error ? <p>{item.error} Fråga {item.change.number}.</p> : <>
            <label className="match-checkbox">
              <input type="checkbox" checked={accepted.includes(index)} disabled={!!busy} onChange={event => {
                const checked = event.target.checked;
                setAccepted(values => checked ? [...values, index] : values.filter(value => value !== index));
              }} /> {item.title} · {item.question}
            </label>
            <p><strong>Nuvarande svar</strong><br />{display(item.before)}</p>
            <p><strong>Föreslagen rättelse</strong><br />{display(item.after)}</p>
            {item.after?.note && <p>{item.after.note}</p>}
          </>}
        </article>)}
      </>}
    </details>
  </section>;
}
