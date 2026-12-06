import { useEffect, useId, useRef, useState } from "react";

export function ApplicationNotes({ notes }: { notes: string }) {
  const id = useId();
  const preview = useRef<HTMLDivElement>(null);
  const content = useRef<HTMLDivElement>(null);
  const [expanded, setExpanded] = useState(false);
  const [overflows, setOverflows] = useState(false);

  useEffect(() => {
    const box = preview.current;
    const text = content.current;
    if (expanded || !box || !text) return;

    const updateOverflow = () => {
      if (box.clientHeight > 0) {
        setOverflows(box.scrollHeight > box.clientHeight);
      }
    };

    const observer = new ResizeObserver(updateOverflow);
    observer.observe(box);
    observer.observe(text);
    updateOverflow();
    return () => observer.disconnect();
  }, [expanded, notes]);

  return <>
    <div ref={preview} id={id} className={expanded ? "notes" : "notes notes-preview-collapsed"}>
      <div ref={content}>{notes}</div>
    </div>
    {(expanded || overflows) && (
      <div className="notes-preview-toggle">
        <button type="button" className="secondary notes-expander" aria-expanded={expanded} aria-controls={id}
          onClick={() => setExpanded((current) => !current)}>
          {expanded ? "Visa mindre" : "Visa hela anteckningen"}
        </button>
      </div>
    )}
  </>;
}

export function ApplicationNotesField({ notes }: { notes?: string }) {
  const id = useId();
  const [expanded, setExpanded] = useState(false);

  return <div className="wide application-notes-field">
    <label htmlFor={id}>Anteckningar <span>(valfritt)</span></label>
    <textarea id={id} name="notes" defaultValue={notes} maxLength={2000} rows={expanded ? 10 : 3} />
    <button type="button" className="secondary notes-expander" aria-expanded={expanded} aria-controls={id}
      onClick={() => setExpanded((current) => !current)}>
      {expanded ? "Mindre anteckningsfält" : "Större anteckningsfält"}
    </button>
  </div>;
}
