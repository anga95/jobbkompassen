import { useRef, useState, type ReactNode } from "react";

export type ScreeningAnswer =
  | { kind: "text"; question: string; answer: string; maxLength: number | null; note: string | null }
  | { kind: "manual" | "missing"; question: string; answer: null; maxLength: null; note: string };

export type Screening = { answers: ScreeningAnswer[]; note: string | null };

export const screeningInstructions = `
För annonser med "screening", förbered även svar på urvalsfrågorna. Använd den inklistrade formulärtexten om den finns. Om bara ansökningslänken finns, försök läsa just den sidan utan att logga in, ändra något eller skicka formuläret. Om frågorna inte går att läsa, returnera en tom lista och be användaren klistra in dem i note.
Lägg fältet "screening" i matchningen för den annonsen:
{"answers":[{"kind":"text","question":"frågan med nummer om det finns","answer":"bara texten som ska klistras in","maxLength":500,"note":null}],"note":null}
Behåll frågornas ordning och ursprungliga lydelse. För varje fråga, använd:
- "text": skriv ett kort svar i jag-form baserat på bifogade CV:n och uttryckligen angivna kandidatfakta. Ange maxLength som heltal om formuläret anger en teckengräns (t.ex. 500 vid 0 / 500), annars null. Skriv inom den gränsen. Ange bara styrkta perioder och skilj kalenderperiod från deltidsarbete. Hitta inte på examen, titlar, årtal, arbetslivserfarenhet eller krav. Räkna inte utbildning som arbetslivserfarenhet.
- "missing": när fakta saknas eller en följdfråga beror på ett ännu obekräftat Ja/Nej. Sätt answer och maxLength till null och skriv i note vad användaren behöver fylla i. Använd inte ett svar som X för att ersätta ett okänt Nej.
- "manual": för Ja/Nej, listval, kryssrutor, samtycken, skyddade personuppgifter, bekräftelser och filuppladdningar. Sätt answer och maxLength till null och ange kort i note vad användaren själv ska kontrollera eller göra. Välj inte alternativ eller bekräftelser åt användaren.
Skriv inga instruktioner, rubriker eller platshållare i själva svarstexten. Uppgifter som behöver kontrolleras hör hemma i note. Om samtliga frågor gick att läsa kan screening.note vara null.
`;

export function parseScreening(value: unknown): Screening {
  if (typeof value !== "object" || value === null) throw new Error();
  const { answers, note } = value as Record<string, unknown>;
  if (!Array.isArray(answers) || answers.length > 60 ||
    (note !== null && (typeof note !== "string" || !note.trim() || note.length > 3000)) ||
    (!answers.length && !note)) throw new Error();
  const reviewed: ScreeningAnswer[] = answers.map((entry: unknown) => {
    if (typeof entry !== "object" || entry === null) throw new Error();
    const { kind, question, answer, maxLength, note } = entry as Record<string, unknown>;
    if (typeof question !== "string" || !question.trim() || question.length > 4000 ||
      (note !== null && (typeof note !== "string" || !note.trim() || note.length > 3000))) throw new Error();
    if (kind === "text" && typeof answer === "string" && answer.trim() && answer.length <= 20000 &&
      (maxLength === null || (typeof maxLength === "number" && Number.isSafeInteger(maxLength) && maxLength > 0))) {
      return { kind, question, answer, maxLength, note };
    }
    if ((kind === "missing" || kind === "manual") && answer === null && maxLength === null && typeof note === "string") {
      return { kind, question, answer, maxLength, note };
    }
    throw new Error();
  });
  return { answers: reviewed, note };
}

function TextAnswer({ item, onSave }: {
  item: Extract<ScreeningAnswer, { kind: "text" }>;
  onSave?: (value: string) => Promise<boolean>;
}) {
  const [answer, setAnswer] = useState(item.answer);
  const [message, setMessage] = useState("");
  const [saving, setSaving] = useState(false);
  const field = useRef<HTMLTextAreaElement>(null);
  const tooLong = item.maxLength !== null && answer.length > item.maxLength;
  return <>
    <label>{item.question}
      <textarea ref={field} rows={4} value={answer} aria-invalid={tooLong || undefined} disabled={saving}
        onChange={(event) => { setAnswer(event.target.value); setMessage(""); }} />
    </label>
    {item.note && <p className="notes">{item.note}</p>}
    <div className="actions">
      <button type="button" className="secondary" disabled={tooLong || !answer.trim()}
        aria-label={`Kopiera svar: ${item.question}`} onClick={async () => {
          try {
            await navigator.clipboard.writeText(answer);
            setMessage("Svaret kopierades.");
          } catch {
            field.current?.focus();
            field.current?.select();
            setMessage("Texten är markerad. Tryck ⌘C eller Ctrl+C för att kopiera.");
          }
        }}>Kopiera</button>
      {onSave && <button type="button" disabled={saving || tooLong || answer === item.answer} onClick={async () => {
        setSaving(true);
        try {
          const saved = await onSave(answer);
          setMessage(saved ? "Svaret sparades." : "Svaret kunde inte sparas.");
        } finally {
          setSaving(false);
        }
      }}>Spara ändring</button>}
      <span className="count">{answer.length}{item.maxLength !== null && ` / ${item.maxLength}`} tecken</span>
      {tooLong && <p role="alert">Korta svaret innan du kopierar det.</p>}
      <span role="status">{message}</span>
    </div>
  </>;
}

export function ScreeningResponses({ screening, formUrl, extra, onSaveText }: {
  screening: Screening; formUrl?: string; extra?: (index: number) => ReactNode;
  onSaveText?: (index: number, answer: string) => Promise<boolean>;
}) {
  return <div className="screening-answers">
    <h4>Urvalsfrågor</h4>
    {formUrl && <a href={formUrl} target="_blank" rel="noopener noreferrer">Öppna ansökningsformuläret ↗</a>}
    {screening.note && <p className="notes">{screening.note}</p>}
    <p>Kontrollera svaren innan du klistrar in dem i arbetsgivarens formulär.</p>
    {screening.answers.map((item, index) => <div className="screening-answer" key={index}>
      {item.kind === "text" ? <TextAnswer key={item.answer} item={item}
        onSave={onSaveText && (answer => onSaveText(index, answer))} /> : <>
        <strong>{item.question}</strong>
        <p className="notes">{item.kind === "manual" ? "Besvaras i formuläret:" : "Uppgift saknas:"} {item.note}</p>
      </>}
      {extra?.(index)}
    </div>)}
  </div>;
}
