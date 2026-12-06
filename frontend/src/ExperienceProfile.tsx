import { useEffect, useState, type FormEvent } from "react";

export type ExperienceFact = { question: string; facts: string };
type Experience = ExperienceFact & { id: number };
const profileApi = "/api/experience-profile";
const emptyFact: ExperienceFact = { question: "", facts: "" };

export async function saveExperience(fact: ExperienceFact, id?: number): Promise<Experience> {
  const response = await fetch(id === undefined ? profileApi : `${profileApi}/${id}`, {
    method: id === undefined ? "POST" : "PUT",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ question: fact.question, facts: fact.facts }),
    signal: AbortSignal.timeout(12000),
  });
  if (!response.ok) throw new Error();
  return response.json();
}

export function ExperienceProfile() {
  const [entries, setEntries] = useState<Experience[]>();
  const [edition, setEdition] = useState<{ id?: number; fact: ExperienceFact }>();
  const [pendingDelete, setPendingDelete] = useState<number>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [message, setMessage] = useState("");
  const [reload, setReload] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    fetch(profileApi, { signal: AbortSignal.any([controller.signal, AbortSignal.timeout(12000)]) })
      .then(async response => {
        if (!response.ok) throw new Error();
        setEntries(await response.json());
      })
      .catch(() => { if (!controller.signal.aborted) setError("Erfarenhetsprofilen kunde inte hämtas."); });
    return () => controller.abort();
  }, [reload]);

  async function save(event: FormEvent) {
    event.preventDefault();
    if (!edition) return;
    setBusy(true);
    setError("");
    setMessage("");
    try {
      const entry = await saveExperience(edition.fact, edition.id);
      setEntries(previous => [entry, ...(previous ?? []).filter(item => item.id !== entry.id)]);
      setEdition(undefined);
      setMessage("Erfarenheten sparades.");
    } catch {
      setError("Erfarenheten kunde inte sparas.");
    } finally {
      setBusy(false);
    }
  }

  async function remove(entry: Experience) {
    setBusy(true);
    setError("");
    setMessage("");
    try {
      const response = await fetch(`${profileApi}/${entry.id}`, { method: "DELETE", signal: AbortSignal.timeout(12000) });
      if (!response.ok && response.status !== 404) throw new Error();
      setEntries(previous => previous?.filter(item => item.id !== entry.id));
      setPendingDelete(undefined);
      setMessage("Erfarenheten togs bort.");
    } catch {
      setError("Erfarenheten kunde inte tas bort.");
    } finally {
      setBusy(false);
    }
  }

  return <section aria-label="Sparade erfarenheter">
    <p>Här sparar du bekräftade uppgifter som Strata kan använda när du förbereder urvalssvar.</p>
    {error && <p role="alert" className="error">{error}</p>}
    {message && <p role="status">{message}</p>}
    {!entries && (error
      ? <button type="button" onClick={() => { setError(""); setReload(value => value + 1); }}>Försök igen</button>
      : <p role="status">Hämtar erfarenheter…</p>)}
    {entries && !edition && <button type="button" disabled={busy} onClick={() => {
      setPendingDelete(undefined);
      setEdition({ fact: emptyFact });
    }}>Lägg till erfarenhet</button>}
    {edition && <form onSubmit={save}>
      <label>Fråga eller ämne
        <input required maxLength={4000} value={edition.fact.question}
          onChange={event => setEdition({ ...edition, fact: { ...edition.fact, question: event.target.value } })} />
      </label>
      <label>Din bekräftade erfarenhet
        <textarea required rows={4} maxLength={2000} value={edition.fact.facts}
          onChange={event => setEdition({ ...edition, fact: { ...edition.fact, facts: event.target.value } })} />
      </label>
      <div className="actions">
        <button type="submit" disabled={busy || !edition.fact.question.trim() || !edition.fact.facts.trim()}>Spara</button>
        <button type="button" className="secondary" disabled={busy} onClick={() => setEdition(undefined)}>Avbryt</button>
      </div>
    </form>}
    {entries?.length === 0 && !edition && <p>Du har inga sparade erfarenheter än.</p>}
    {entries?.map(entry => <article className="screening-answer" key={entry.id}>
      <h3>{entry.question}</h3>
      <p className="job-description">{entry.facts}</p>
      <div className="actions">
        {pendingDelete === entry.id ? <>
          <button type="button" disabled={busy} onClick={() => void remove(entry)}>Bekräfta borttagning</button>
          <button type="button" className="secondary" disabled={busy} onClick={() => setPendingDelete(undefined)}>Avbryt</button>
        </> : <>
          <button type="button" className="secondary" disabled={busy || !!edition} onClick={() => {
            setPendingDelete(undefined);
            setEdition({ id: entry.id, fact: entry });
          }}>Ändra</button>
          <button type="button" className="secondary" disabled={busy || !!edition} onClick={() => setPendingDelete(entry.id)}>Ta bort</button>
        </>}
      </div>
    </article>)}
  </section>;
}
