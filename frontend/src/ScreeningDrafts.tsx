import { useState } from "react";
import { saveExperience, type ExperienceFact } from "./ExperienceProfile";
import { ScreeningResponses, type Screening } from "./ScreeningAnswers";

type Question = {
  title: string;
  help: string;
  options: string[];
  multiple: boolean;
  confirmation: boolean;
  maxLength: number | null;
};
type Form = { url: string | null; questions: Question[]; note: string | null };
type Draft = { answer: string; choices: string[]; note: string; followUp: string; experienceSources: string[] };
type Result = { form: Form; drafts: Draft[]; model?: string | null; promptVersion?: string | null };
export type SavedAnswer = { answer: string; choices: string[]; note: string };
type Workspace = { revision: string; snapshot: {
  result: Result; input: { facts: string; pasted: string; supplements: ExperienceFact[] };
  edits: Record<string, SavedAnswer>;
} };
type HistoryEntry = {
  revision: string;
  event: keyof typeof historyLabels;
  recordedAt: string;
  payload: {
    result?: Result;
    edits?: Record<string, SavedAnswer>;
    model?: string;
    promptVersion?: string;
    changes?: { key: { source: string; id: string }; revision: string; number: number; edit: SavedAnswer }[];
  };
};
const historyLabels = {
  generated: "Utkast skapat", edited: "Egen redigering", approved: "Godkända rättelser",
  review: "ChatGPT-granskning", legacy: "Tidigare sparade svar",
};

function ScreeningHistory({ url, form, onReview }: {
  url: string; form: Form; onReview?: (changes: NonNullable<HistoryEntry["payload"]["changes"]>) => void;
}) {
  const [history, setHistory] = useState<HistoryEntry[]>([]);
  const [page, setPage] = useState(0);
  const [more, setMore] = useState(true);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(false);

  async function load(nextPage: number) {
    setLoading(true);
    setError(false);
    try {
      const response = await fetch(`${url}/history?page=${nextPage}`, { signal: AbortSignal.timeout(10000) });
      if (!response.ok) throw new Error();
      const entries: HistoryEntry[] = await response.json();
      setHistory(previous => nextPage === 0 ? entries : [...previous, ...entries]);
      setPage(nextPage + 1);
      setMore(entries.length === 10);
    } catch {
      setError(true);
    } finally {
      setLoading(false);
    }
  }

  return <details className="screening-inputs" onToggle={event => {
    if (event.currentTarget.open && !loading) void load(0);
  }}>
    <summary>Svarshistorik</summary>
    {history.map(({ event, recordedAt, payload }, index) => {
      const model = payload.result?.model ?? payload.model;
      const version = payload.result?.promptVersion ?? payload.promptVersion;
      const answers = payload.changes?.map(change => ({ title: form.questions[change.number - 1]?.title ?? `Fråga ${change.number}`,
        answer: change.edit })) ?? payload.result?.form.questions.map((question, questionIndex) => ({
        title: question.title, answer: payload.edits?.[questionIndex + 1] ?? payload.result?.drafts[questionIndex],
      }));
      return <details key={`${recordedAt}/${index}`}>
        <summary>{historyLabels[event]} · {new Date(recordedAt).toLocaleString("sv-SE")}{model ? ` · ${model}` : ""}</summary>
        {version && <p className="count">Instruktionsversion {version.slice(0, 12)}</p>}
        {payload.changes?.length === 0 && <p>Inga ändringsförslag.</p>}
        <ol>{answers?.map(({ title, answer }, questionIndex) => <li key={questionIndex}>
          <strong>{title}</strong>
          <p>{answer?.answer || answer?.choices.join(" · ") || "Inget svar"}</p>
          {answer?.note && <p>{answer.note}</p>}
        </li>)}</ol>
        {payload.changes?.length && onReview ? <button type="button" className="secondary"
          onClick={() => onReview(payload.changes ?? [])}>Visa förslagen för godkännande</button> : null}
      </details>;
    })}
    {!loading && !error && page > 0 && !history.length && <p>Ingen svarshistorik finns.</p>}
    {loading && <p role="status">Läser historiken…</p>}
    {error && <p role="alert" className="error">Kunde inte läsa svarshistoriken.</p>}
    {!loading && page > 0 && more && <button type="button" className="secondary"
      onClick={() => void load(page)}>Visa äldre versioner</button>}
  </details>;
}

function ChoiceEditor({ question, initial, onSave }: {
  question: Question; initial: string[]; onSave: (choices: string[]) => Promise<boolean>;
}) {
  const [choices, setChoices] = useState(initial);
  const [saving, setSaving] = useState(false);
  return <details className="screening-inputs">
    <summary>Ändra val</summary>
    {question.options.map(option => <label className="match-checkbox" key={option}>
      <input type="checkbox" checked={choices.includes(option)} disabled={saving} onChange={event => {
        const checked = event.target.checked;
        setChoices(previous => checked ? question.multiple ? [...previous, option] : [option]
          : previous.filter(choice => choice !== option));
      }} /> {option}
    </label>)}
    <button type="button" className="secondary" disabled={saving || choices.join("\n") === initial.join("\n")}
      onClick={async () => {
        setSaving(true);
        try {
          await onSave(choices);
        } finally {
          setSaving(false);
        }
      }}>Spara val</button>
  </details>;
}

function ExperienceSupplement({ question, followUp, savedForApplication, disabled, onApply, onSaved }: {
  question: string; followUp: string; savedForApplication?: string; disabled: boolean;
  onApply: (fact: ExperienceFact) => void; onSaved: () => void;
}) {
  const [facts, setFacts] = useState(savedForApplication ?? "");
  const [saving, setSaving] = useState(false);
  const [message, setMessage] = useState("");
  const [failed, setFailed] = useState(false);

  async function saveToProfile() {
    setSaving(true);
    setMessage("");
    setFailed(false);
    try {
      await saveExperience({ question, facts: facts.trim() });
      onSaved();
      setMessage("Sparat i erfarenhetsprofilen. Förbered svaren igen för att använda uppgiften.");
    } catch {
      setFailed(true);
      setMessage("Uppgiften kunde inte sparas i erfarenhetsprofilen.");
    } finally {
      setSaving(false);
    }
  }

  return <details className="screening-inputs" open={followUp ? true : undefined}>
    <summary>Komplettera med din erfarenhet</summary>
    <label>{followUp || "Vad vill du komplettera med för den här frågan?"}
      <textarea rows={3} maxLength={2000} value={facts} disabled={saving}
        onChange={event => { setFacts(event.target.value); setMessage(""); setFailed(false); }} />
    </label>
    <div className="actions">
      <button type="button" className="secondary" disabled={disabled || saving || !facts.trim()} onClick={() => {
        onApply({ question, facts: facts.trim() });
        setFailed(false);
        setMessage("Uppgiften används nästa gång du förbereder svar för den här ansökan.");
      }}>Använd i den här ansökan</button>
      <button type="button" disabled={disabled || saving || !facts.trim() || question.length > 4000}
        onClick={() => void saveToProfile()}>Spara för framtida ansökningar</button>
    </div>
    {message && <p role={failed ? "alert" : "status"} className={failed ? "error" : undefined}>{message}</p>}
  </details>;
}

export function ScreeningDrafts({ url, cvId, configured, onReview }: {
  url: string; cvId: number | undefined; configured?: boolean;
  onReview?: (changes: NonNullable<HistoryEntry["payload"]["changes"]>) => void;
}) {
  const [form, setForm] = useState<Form>();
  const [facts, setFacts] = useState("");
  const [pasted, setPasted] = useState("");
  const [result, setResult] = useState<Result>();
  const [workspace, setWorkspace] = useState<Workspace>();
  const [supplements, setSupplements] = useState<ExperienceFact[]>([]);
  const [busy, setBusy] = useState("");
  const [error, setError] = useState("");
  const [message, setMessage] = useState("");

  function showSaved(saved: Workspace) {
    setWorkspace(saved);
    setResult(saved.snapshot.result);
    setForm(saved.snapshot.result.form);
  }

  async function getSaved() {
    const response = await fetch(`${url}/workspace`, { signal: AbortSignal.timeout(10000) });
    if (response.status === 404) return;
    if (!response.ok) throw new Error();
    return await response.json() as Workspace;
  }

  async function load() {
    setError("");
    setBusy("Hämtar urvalsfrågor…");
    try {
      const saved = await getSaved();
      if (saved) {
        showSaved(saved);
        setFacts(saved.snapshot.input.facts);
        setPasted(saved.snapshot.input.pasted);
        setSupplements(saved.snapshot.input.supplements);
        return;
      }
      const response = await fetch(url, { signal: AbortSignal.timeout(28000) });
      if (!response.ok) throw new Error();
      setForm(await response.json());
    } catch {
      setError("Frågorna kunde inte hämtas. Du kan klistra in fritextfrågorna nedan.");
      setForm({ url: null, questions: [], note: null });
    } finally {
      setBusy("");
    }
  }

  async function draft() {
    setError("");
    setMessage("");
    setBusy("ChatGPT förbereder svar…");
    try {
      const response = await fetch(url, {
        method: "POST", headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ cvId, facts, pasted, supplements }), signal: AbortSignal.timeout(600000),
      });
      if (response.status === 409) {
        setError("En körning pågår, eller utkastet har ändrats. Stäng och öppna vyn igen innan du försöker på nytt.");
        return;
      }
      if (response.status === 401) {
        setError("Anslut ChatGPT under CV och brev för att fortsätta.");
        return;
      }
      if (response.status === 429) {
        setError("ChatGPT:s användningsgräns nåddes. Försök igen senare.");
        return;
      }
      if (!response.ok) throw new Error();
      const saved = await getSaved();
      if (!saved) throw new Error();
      showSaved(saved);
      setMessage("Utkasten sparades.");
    } catch {
      setError("ChatGPT kunde inte ta fram svaren. Kontrollera CV:t och försök igen.");
    } finally {
      setBusy("");
    }
  }

  async function saveEdit(index: number, edit: SavedAnswer) {
    if (!workspace) return false;
    setError("");
    setMessage("");
    try {
      const response = await fetch(`${url}/workspace`, {
        method: "PUT", headers: { "Content-Type": "application/json" }, signal: AbortSignal.timeout(10000),
        body: JSON.stringify({ revision: workspace.revision, number: index + 1, edit }),
      });
      if (response.status === 409) {
        setError("Utkastet har ändrats. Ladda om de sparade svaren och försök igen.");
        return false;
      }
      if (!response.ok) throw new Error();
      showSaved(await response.json());
      setMessage("Ändringen sparades.");
      return true;
    } catch {
      setError("Ändringen kunde inte sparas.");
      return false;
    }
  }

  const edits = workspace?.snapshot.edits ?? {};
  const screening: Screening | undefined = result && {
    note: result.form.note,
    answers: result.form.questions.map((question, index) => {
      const item = edits[index + 1] ?? result.drafts[index];
      if (!question.confirmation && !question.options.length && (workspace || item.answer)) {
        return { kind: "text", question: question.title, answer: item.answer, maxLength: question.maxLength,
          note: [question.help, item.note].filter(Boolean).join(" ") || null };
      }
      if (question.confirmation || question.options.length) {
        const options = question.confirmation ? "" : `Alternativ: ${question.options.join(" · ")}. `;
        const choices = item.choices.length ? `${edits[index + 1] ? "Sparade val" : "Förslag att kontrollera"}: ${item.choices.join(" · ")}. ` : "";
        return { kind: "manual", question: question.title, answer: null, maxLength: null,
          note: options + choices + item.note };
      }
      return { kind: "missing", question: question.title, answer: null, maxLength: null,
        note: item.note || "Mer underlag behövs." };
    }),
  };

  return <details className="screening-inputs screening-answers" onToggle={(event) => {
    if (event.currentTarget.open && !form && !busy) void load();
  }}>
    <summary>Urvalsfrågor och svarsförslag</summary>
    {form && <>
      {form.url && !result && <a href={form.url} target="_blank" rel="noopener noreferrer">Öppna ansökningsformuläret ↗</a>}
      {form.note && <p>{form.note}</p>}
      {form.questions.length > 0 && !result && <details>
        <summary>Visa {form.questions.length} urvalsfrågor</summary>
        <ol>{form.questions.map((question, index) => <li key={index}>{question.title}
          {question.help && <p>{question.help}</p>}
          {question.options.length > 0 && <p>{question.options.join(" · ")}</p>}
        </li>)}</ol>
      </details>}
      {(!form.questions.length || !!workspace?.snapshot.input.pasted) && <label>Fritextfrågor, en per rad
        <textarea rows={4} maxLength={8000} value={pasted} onChange={event => setPasted(event.target.value)} />
      </label>}
      <label>Komplettera med fakta, till exempel teknik, språk eller önskat lönespann
        <textarea rows={3} maxLength={6000} value={facts} onChange={event => setFacts(event.target.value)} />
      </label>
      <div className="actions">
        <button type="button" disabled={!!busy || !cvId || configured === false || (!form.questions.length && !pasted.trim())}
          onClick={() => void draft()}>Förbered svar med ChatGPT</button>
        {!cvId && <span>Välj ett CV ovan.</span>}
        {configured === false && <span>Anslut ChatGPT under CV och brev.</span>}
        {workspace && <button type="button" className="secondary" disabled={!!busy} onClick={() => void load()}>
          Ladda sparade svar
        </button>}
      </div>
      <p className="count">ChatGPT får valt CV, urvalsfrågor, annonstext, dina kompletteringar och relevanta uppgifter ur erfarenhetsprofilen.</p>
      {result && <p className="count" title={result.promptVersion ?? undefined}>
        {result.model ? `Utkast från ChatGPT · ${result.model}` : "Tidigare sparat utkast"}
      </p>}
      {workspace && <ScreeningHistory key={workspace.revision} url={url} form={form} onReview={onReview} />}
      {screening && result && <ScreeningResponses screening={screening} formUrl={result.form.url ?? undefined}
        onSaveText={workspace ? (index, answer) => saveEdit(index, { answer, choices: [], note: "" }) : undefined}
        extra={index => {
        const question = result.form.questions[index];
        const item = result.drafts[index];
        const edit = edits[index + 1];
        const choices = edit?.choices ?? item.choices;
        return <>
          {edit && <p className="notes">Granskat svar</p>}
          {!edit && !!item.experienceSources.length && <p className="notes">
            Från erfarenhetsprofilen — {item.experienceSources.join(" · ")}
          </p>}
          {workspace && !question.confirmation && !!question.options.length && <ChoiceEditor key={choices.join("\n")}
            question={question} initial={choices} onSave={values => saveEdit(index, { answer: "", choices: values, note: "" })} />}
          {!question.confirmation && <ExperienceSupplement key={question.title} question={question.title}
            followUp={edit ? "" : item.followUp} disabled={!!busy}
            savedForApplication={supplements.find(fact => fact.question === question.title)?.facts}
            onApply={fact => setSupplements(previous => [...previous.filter(value => value.question !== fact.question), fact])}
            onSaved={() => setSupplements(previous => previous.filter(value => value.question !== question.title))} />}
        </>;
      }} />}
    </>}
    {busy && <p role="status">{busy}</p>}
    {message && <p role="status">{message}</p>}
    {error && <p role="alert" className="error">{error}</p>}
  </details>;
}
