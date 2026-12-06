import { useEffect, useState } from "react";

const api = "/api/automation-settings";
const scheduleHours = Array.from({ length: 24 }, (_, i) => i);
const scheduleMinutes = Array.from({ length: 60 }, (_, i) => i);
const twoDigits = (value: number) => String(value).padStart(2, "0");
type Telegram = { enabled: boolean; time: string; preferences: string };
type Mail = { enabled: boolean; cron: string; folder: string };

function useSetting<T>(name: "telegram" | "mail") {
  const [value, setValue] = useState<T>();
  const [message, setMessage] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [reload, setReload] = useState(0);
  useEffect(() => {
    const controller = new AbortController();
    fetch(`${api}/${name}`, { signal: AbortSignal.any([controller.signal, AbortSignal.timeout(8000)]) })
      .then(async response => {
        if (!response.ok) throw new Error();
        setValue(await response.json());
      })
      .catch(() => {
        if (!controller.signal.aborted) setError("Inställningarna kunde inte läsas.");
      });
    return () => controller.abort();
  }, [name, reload]);

  async function save() {
    setBusy(true);
    setMessage("");
    setError("");
    try {
      const response = await fetch(`${api}/${name}`, {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(value),
        signal: AbortSignal.timeout(8000),
      });
      if (!response.ok) throw new Error();
      setValue(await response.json());
      setMessage("Inställningarna sparades.");
    } catch {
      setError("Kunde inte spara. Kontrollera uppgifterna och försök igen.");
    } finally {
      setBusy(false);
    }
  }

  return { value, busy, message, error, save,
    change: (settings: T) => { setValue(settings); setError(""); setMessage(""); },
    retry: () => { setError(""); setReload(current => current + 1); },
  };
}

function SettingsStatus({ message, error, retry }: { message: string; error: string; retry?: () => void }) {
  return <>
    {message && <p role="status">{message}</p>}
    {error && <p role="alert" className="error">{error}</p>}
    {retry && (error ? <button type="button" className="secondary" onClick={retry}>Försök igen</button>
      : <p role="status">Hämtar inställningarna…</p>)}
  </>;
}

function TelegramSettings() {
  const { value, busy, message, error, save, change, retry } = useSetting<Telegram>("telegram");
  return <section aria-labelledby="telegram-settings">
    <h2 id="telegram-settings">Telegram</h2>
    {value && <form onSubmit={event => { event.preventDefault(); void save(); }}>
      <label className="match-checkbox"><input type="checkbox" checked={value.enabled}
        onChange={event => change({ ...value, enabled: event.target.checked })} /> Dagligt utskick aktivt</label>
      <label>Tid för utskick, svensk tid
        <input type="time" required value={value.time} onChange={event => change({ ...value, time: event.target.value })} />
      </label>
      <label>Jobbpreferenser för rangordning
        <textarea rows={4} maxLength={6000} value={value.preferences}
          onChange={event => change({ ...value, preferences: event.target.value })} />
      </label>
      <p className="notes">Ett tomt fält använder Telegram-tjänstens befintliga jobbpreferenser.</p>
      <button type="submit" disabled={busy}>{busy ? "Sparar…" : "Spara Telegram"}</button>
    </form>}
    <SettingsStatus message={message} error={error} retry={value ? undefined : retry} />
  </section>;
}

function hourly(cron: string) {
  const match = /^0 (\d{1,2}) (\*|\d{1,2})(?:-(\d{1,2}))? \* \* \*$/.exec(cron);
  if (!match) return;
  const from = match[2] === "*" ? 0 : Number(match[2]);
  const through = match[2] === "*" ? 23 : Number(match[3] ?? match[2]);
  return { minute: Number(match[1]), from, through };
}

function MailSettings() {
  const { value, busy, message, error, save, change, retry } = useSetting<Mail>("mail");
  const hours = value && hourly(value.cron);
  function changeHours(next: NonNullable<typeof hours>) {
    if (!value) return;
    const range = next.from === next.through ? next.from : `${next.from}-${next.through}`;
    change({ ...value, cron: `0 ${next.minute} ${range} * * *` });
  }
  return <section aria-labelledby="mail-settings">
    <h2 id="mail-settings">Jobbmejl</h2>
    {value && <form onSubmit={event => { event.preventDefault(); void save(); }}>
      <label className="match-checkbox"><input type="checkbox" checked={value.enabled}
        onChange={event => change({ ...value, enabled: event.target.checked })} /> Automatisk Outlook-synk aktiv</label>
      <label>Outlook-mapp
        <input required maxLength={200} value={value.folder} onChange={event => change({ ...value, folder: event.target.value })} />
      </label>
      {hours && <div className="actions">
        <label>Första timmen
          <select value={hours.from} onChange={event => changeHours({ ...hours, from: Number(event.target.value) })}>
            {scheduleHours.map(hour => <option key={hour} value={hour}>{twoDigits(hour)}</option>)}
          </select>
        </label>
        <label>Sista timmen
          <select value={hours.through} onChange={event => changeHours({ ...hours, through: Number(event.target.value) })}>
            {scheduleHours.map(hour => <option key={hour} value={hour}>{twoDigits(hour)}</option>)}
          </select>
        </label>
        <label>Minut i timmen
          <select value={hours.minute} onChange={event => changeHours({ ...hours, minute: Number(event.target.value) })}>
            {scheduleMinutes.map(minute => <option key={minute} value={minute}>{twoDigits(minute)}</option>)}
          </select>
        </label>
      </div>}
      <details open={!hours || undefined}>
        <summary>Avancerat schema</summary>
        <label>Cron-uttryck, svensk tid
          <input required maxLength={100} value={value.cron} onChange={event => change({ ...value, cron: event.target.value })} />
        </label>
      </details>
      {hours && hours.from > hours.through && <p role="alert">Sista timmen måste vara samma eller senare än första timmen.</p>}
      <button type="submit" disabled={busy || !value.folder.trim() || !!hours && hours.from > hours.through}>
        {busy ? "Sparar…" : "Spara jobbmejl"}
      </button>
    </form>}
    <SettingsStatus message={message} error={error} retry={value ? undefined : retry} />
  </section>;
}

export function AutomationSettings() {
  return <><TelegramSettings /><MailSettings /></>;
}
