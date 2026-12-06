import { useState, type FormEvent } from "react";

export type DocumentKind = "CV" | "COVER_LETTER";
export type ApplicationDocument = { id: number; kind: DocumentKind; title: string; hasPdf: boolean };
export const documentApi = "/api/application-documents";

export function documentUrl(id: number) {
  return `${documentApi}/${id}/file`;
}

export async function saveDocument(data: FormData): Promise<ApplicationDocument> {
  const response = await fetch(documentApi, { method: "POST", body: data, signal: AbortSignal.timeout(15000) });
  if (!response.ok) throw new Error();
  return response.json();
}

export function DocumentLibrary({ documents, loadFailed, onReload, onAdded }: {
  documents: ApplicationDocument[];
  loadFailed: boolean;
  onReload: () => void;
  onAdded: (document: ApplicationDocument) => void;
}) {
  const [format, setFormat] = useState("pdf");
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState("");
  const [error, setError] = useState("");

  async function add(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = event.currentTarget;
    const data = new FormData(form);
    const file = data.get("file");
    setError("");
    setMessage("");
    if (file instanceof File && file.size > 1024 * 1024) {
      setError("En PDF får vara högst 1 MB.");
      return;
    }
    setBusy(true);
    try {
      onAdded(await saveDocument(data));
      form.reset();
      setMessage("Dokumentet sparades.");
    } catch {
      setError("Dokumentet kunde inte sparas. Kontrollera uppgifterna eller försök igen.");
    } finally {
      setBusy(false);
    }
  }

  return <section aria-labelledby="documents-heading">
    <h2 id="documents-heading">Dokumentbibliotek</h2>
    <p>Spara varje CV eller brev med ett namn som gör versionen lätt att hitta.</p>
    <form className="application-form" onSubmit={add}>
      <fieldset disabled={busy}>
        <label>Typ<select name="kind"><option value="CV">CV</option><option value="COVER_LETTER">Personligt brev</option></select></label>
        <label>Namn<input name="title" maxLength={200} required /></label>
        <label>Format<select value={format} onChange={(event) => setFormat(event.target.value)}>
          <option value="pdf">PDF</option><option value="text">Text</option>
        </select></label>
        {format === "pdf" ? <label>PDF, högst 1 MB<input name="file" type="file" accept=".pdf,application/pdf" required /></label>
          : <label className="wide">Dokumenttext<textarea name="body" rows={6} maxLength={20000} required /></label>}
        <button>Spara dokument</button>
      </fieldset>
    </form>
    {error && <p role="alert">{error}</p>}
    <p role="status">{message}</p>
    {loadFailed && <p role="alert">Kunde inte läsa dokumenten. <button className="secondary" onClick={onReload}>Försök igen</button></p>}
    {documents.length > 0 && <ul>{documents.map((document) => <li key={document.id}>
      {document.kind === "CV" ? "CV" : "Personligt brev"} · <a href={documentUrl(document.id)}>{document.title}</a>
    </li>)}</ul>}
  </section>;
}

export function DocumentSelect({ documents, kind, name, selected, disabled }: {
  documents: ApplicationDocument[];
  kind: DocumentKind;
  name: string;
  selected?: number | null;
  disabled?: boolean;
}) {
  const options = documents.filter((document) => document.kind === kind);
  return <label>{kind === "CV" ? "Använt CV" : "Använt personligt brev"}
    <select name={name} defaultValue={selected ?? ""} disabled={disabled}>
      <option value="">Ej angivet</option>
      {selected != null && !options.some(({ id }) => id === selected) && <option value={selected}>Dokument #{selected}</option>}
      {options.map(({ id, title }) => <option value={id} key={id}>{title} (#{id})</option>)}
    </select>
  </label>;
}
