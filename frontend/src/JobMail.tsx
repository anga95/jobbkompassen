import { useEffect, useState } from "react";

const api = "/api/job-mail";
type Review = {
  messageId: string;
  receivedOn: string;
  sender: string;
  subject: string;
  evidence: string;
  applicationId: number | null;
  assessment: string | null;
  matchExplanation: string | null;
  state: "PENDING" | "IGNORED" | "CONFIRMED";
};
type History = { mails: Review[]; nextPage: boolean };
type Snapshot = {
  enabled: boolean;
  connected: boolean;
  result: string;
  lastSuccess: string | null;
  reviews: Review[];
};
type Login = { code: string; verificationUri: string; pollSeconds: number };
type Application = { id: number; title: string; employer: string; appliedOn: string; status: string };

async function post(path: string, body: object = {}) {
  const response = await fetch(api + path, {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body),
    signal: AbortSignal.timeout(20000),
  });
  if (!response.ok) throw new Error(String(response.status));
  return response;
}

export function JobMail({ applications, onChange }: { applications: Application[]; onChange: () => void }) {
  const [info, setInfo] = useState<Snapshot>();
  const [login, setLogin] = useState<Login>();
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState("");
  const [historyVersion, setHistoryVersion] = useState(0);

  async function refresh(signal?: AbortSignal) {
    const response = await fetch(api, { cache: "no-store", signal: signal ?? AbortSignal.timeout(8000) });
    if (!response.ok) throw new Error();
    setInfo(await response.json());
  }

  useEffect(() => {
    const controller = new AbortController();
    function load() { void refresh(controller.signal).catch(() => {}); }
    load();
    const timer = window.setInterval(load, 60000);
    return () => { controller.abort(); window.clearInterval(timer); };
  }, []);

  useEffect(() => {
    if (!login) return;
    let cancelled = false;
    let timer: number;
    async function poll() {
      try {
        const result = await (await post("/connect/finish")).json();
        if (cancelled) return;
        if (result.status === "pending") {
          timer = window.setTimeout(poll, login!.pollSeconds * 1000);
          return;
        }
        setLogin(undefined);
        if (result.status === "connected") await refresh();
        else setMessage("Koden är inte längre giltig. Starta anslutningen igen.");
      } catch {
        if (cancelled) return;
        setLogin(undefined);
        setMessage("Kunde inte slutföra anslutningen. Försök igen.");
      }
    }
    timer = window.setTimeout(poll, login.pollSeconds * 1000);
    return () => { cancelled = true; window.clearTimeout(timer); };
  }, [login]);

  async function connect() {
    setBusy(true);
    setMessage("");
    try {
      setLogin(await (await post("/connect")).json());
    } catch {
      setMessage("Kunde inte starta Microsoft-inloggningen.");
    } finally {
      setBusy(false);
    }
  }

  async function decide(review: Review, applicationId: number | null) {
    setBusy(true);
    setMessage("");
    try {
      await post("/review", { messageId: review.messageId, applicationId });
      setInfo(current => current && { ...current, reviews: current.reviews.filter(item => item.messageId !== review.messageId) });
      setHistoryVersion(version => version + 1);
      if (applicationId !== null) onChange();
      setMessage(applicationId === null ? "Förslaget ignorerades." : "Avslaget sparades.");
    } catch (error) {
      if (error instanceof Error && error.message === "409") {
        setMessage("Förslaget är redan hanterat eller beskedet är äldre än ansökans senaste status.");
        void refresh().catch(() => {});
      } else setMessage("Kunde inte spara beslutet. Försök igen.");
    } finally {
      setBusy(false);
    }
  }

  if (!info?.enabled) return null;
  return <details className="filters">
    <summary>Granska jobbmejl ({info.reviews.length})</summary>
    <p>{info.connected ? `Outlook är anslutet · ${info.result}` : "Anslut Outlook för timvis hämtning från Jobb."}</p>
    {info.lastSuccess && <p>Senast synkat {new Date(info.lastSuccess).toLocaleString("sv-SE")}.</p>}
    {!info.connected && !login && <button type="button" disabled={busy} onClick={connect}>Anslut Outlook</button>}
    {login && <p>Öppna <a href={login.verificationUri} target="_blank" rel="noreferrer">Microsofts inloggning</a>
      {" "}och ange <strong>{login.code}</strong>. Låt den här sidan vara öppen.</p>}
    <p role="status">{message}</p>
    {info.reviews.map(review => <MailReview key={review.messageId} review={review}
      applications={applications} busy={busy} decide={decide} />)}
    <MailHistory version={historyVersion} lastSuccess={info.lastSuccess} />
  </details>;
}

function MailNotes({ mail }: { mail: Review }) {
  return <>
    <p><strong>Bedömning</strong> {mail.assessment ?? "Det här mejlet behandlades innan bedömningar började sparas."}</p>
    {mail.evidence && <blockquote>{mail.evidence}</blockquote>}
    <p><strong>Automatisk matchning</strong> {mail.matchExplanation ?? "Ingen matchningsförklaring sparades."}</p>
  </>;
}

function MailHistory({ version, lastSuccess }: { version: number; lastSuccess: string | null }) {
  const [open, setOpen] = useState(false);
  const [page, setPage] = useState(0);
  const [history, setHistory] = useState<History>();
  const [error, setError] = useState(false);

  useEffect(() => {
    if (!open) return;
    const controller = new AbortController();
    setHistory(undefined);
    setError(false);
    fetch(`${api}/history?page=${page}`, { cache: "no-store", signal: controller.signal })
      .then(async response => {
        if (!response.ok) throw new Error();
        const data = await response.json();
        if (!controller.signal.aborted) setHistory(data);
      })
      .catch(() => { if (!controller.signal.aborted) setError(true); });
    return () => controller.abort();
  }, [open, page, version, lastSuccess]);

  return <details onToggle={event => setOpen(event.currentTarget.open)}>
    <summary>Behandlade mejl</summary>
    {error ? <p role="alert">Kunde inte läsa mejlhistoriken.</p> : !history && <p>Läser mejlhistoriken …</p>}
    {history?.mails.length === 0 && <p>Inga mejl på den här sidan.</p>}
    {history?.mails.map(mail => <article className="register-panel" key={mail.messageId}>
      <h3>{mail.subject || (mail.assessment ? "Besked utan ämne" : "Ämne saknas i historiken")}</h3>
      <p>{mail.receivedOn} · {mail.state === "CONFIRMED" ? "Avslag registrerat"
        : mail.evidence ? "Förslaget ignorerades" : "Inget avslagsförslag"}</p>
      <MailNotes mail={mail} />
    </article>)}
    {(page > 0 || history?.nextPage) && <div className="section-heading">
      <button type="button" disabled={page === 0} onClick={() => setPage(page - 1)}>Nyare mejl</button>
      <button type="button" disabled={!history?.nextPage} onClick={() => setPage(page + 1)}>Äldre mejl</button>
    </div>}
  </details>;
}

function MailReview({ review, applications, busy, decide }: {
  review: Review; applications: Application[]; busy: boolean;
  decide: (review: Review, applicationId: number | null) => void;
}) {
  const [selection, setSelection] = useState(review.applicationId?.toString() ?? "");
  const candidates = applications.filter(app => app.appliedOn <= review.receivedOn && app.status !== "REJECTED");
  const selected = candidates.some(app => app.id.toString() === selection) ? selection : "";
  return <article className="register-panel">
    <h3>{review.subject || "Besked utan ämne"}</h3>
    <p>{review.receivedOn} · {review.sender}</p>
    <MailNotes mail={review} />
    <label>Ansökan{" "}
      <select value={selected} onChange={event => setSelection(event.target.value)}>
        <option value="">Välj ansökan</option>
        {candidates.map(app => <option value={app.id} key={app.id}>{app.title} · {app.employer} · {app.appliedOn}</option>)}
      </select>
    </label>
    <div className="section-heading">
      <button type="button" disabled={busy || !selected} onClick={() => decide(review, Number(selected))}>Registrera avslag</button>
      <button type="button" className="secondary" disabled={busy} onClick={() => decide(review, null)}>Ignorera</button>
    </div>
  </article>;
}
