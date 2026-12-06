const mode = document.querySelector('#mode');
const locationFilter = document.querySelector('#location');
const query = document.querySelector('#query');
const onlySaved = document.querySelector('#saved-only');
const sort = document.querySelector('#sort');
const archive = document.querySelector('#saved-archive');
const archiveList = archive.querySelector('ul');
const storageMessage = document.querySelector('#storage-message');
const table = document.querySelector('tbody');
const storageKey = 'jobbkompassen-distansjobb-saved-v1';

function safeUrl(value) {
  try {
    const url = new URL(value);
    return url.protocol === 'https:' && !url.username && !url.password ? url.href : null;
  } catch {
    return null;
  }
}

let saved = new Map();
try {
  saved = new Map(JSON.parse(localStorage.getItem(storageKey) || '[]')
    .filter(([key, job]) => safeUrl(key) && job && typeof job.title === 'string'));
} catch {
  storageMessage.textContent = 'Sparlistan kunde inte läsas från den här webbläsaren.';
}

const rows = [...table.querySelectorAll('tr')].map((row, index) => ({
  element: row,
  index,
  url: row.dataset.url,
  title: row.querySelector('td a').textContent,
  applicationUrl: row.querySelector('.apply')?.href,
  employer: row.dataset.employer,
  mode: row.querySelector('[data-mode]').dataset.mode,
  locations: JSON.parse(row.dataset.locations),
  score: row.dataset.score ? Number(row.dataset.score) : -1,
  text: row.textContent.toLocaleLowerCase('sv'),
  button: row.querySelector('.save-job')
}));
const activeUrls = new Set(rows.map(row => row.url));

function saveChanges() {
  try {
    localStorage.setItem(storageKey, JSON.stringify([...saved]));
    storageMessage.textContent = '';
  } catch {
    storageMessage.textContent = 'Webbläsaren kunde inte spara mellan besöken. Ändringen finns kvar medan sidan är öppen.';
  }
}

function showArchive() {
  archiveList.replaceChildren();
  if (onlySaved.checked) {
    for (const [url, job] of saved) {
      if (activeUrls.has(url)) continue;
      const item = document.createElement('li');
      const link = document.createElement('a');
      link.href = safeUrl(url);
      link.textContent = job.title;
      item.append(link);
      if (job.employer) item.append(' · ' + job.employer);
      const applicationUrl = safeUrl(job.applicationUrl);
      if (applicationUrl) {
        const apply = document.createElement('a');
        apply.href = applicationUrl;
        apply.textContent = 'Ansök ↗';
        item.append(' ', apply);
      }
      const remove = document.createElement('button');
      remove.type = 'button';
      remove.textContent = 'Ta bort';
      remove.setAttribute('aria-label', 'Ta bort ' + job.title + ' från sparlistan');
      remove.addEventListener('click', () => {
        saved.delete(url);
        saveChanges();
        filter();
      });
      item.append(' ', remove);
      archiveList.append(item);
    }
  }
  archive.hidden = archiveList.children.length === 0;
}

function filter() {
  let count = 0;
  const search = query.value.trim().toLocaleLowerCase('sv');
  for (const row of rows) {
    const isSaved = saved.has(row.url);
    const rightMode = mode.value ? row.mode === mode.value
      : onlySaved.checked || row.mode !== 'Distans ej bekräftad';
    const rightLocation = !locationFilter.value || row.locations.includes(locationFilter.value);
    row.element.hidden = !(rightMode && rightLocation && row.text.includes(search)
      && (!onlySaved.checked || isSaved));
    if (!row.element.hidden) count++;
    row.button.textContent = isSaved ? 'Sparad ✓' : 'Spara';
    row.button.setAttribute('aria-pressed', String(isSaved));
  }
  document.querySelector('#count').textContent = count + ' visas · ' + saved.size + ' sparade';
  showArchive();
}

function reorder() {
  const byScore = sort?.value === 'score';
  for (const row of [...rows].sort((a, b) => {
    if (byScore && a.score !== b.score) return b.score - a.score;
    return a.index - b.index;
  })) {
    table.append(row.element);
  }
}

for (const row of rows) {
  row.button.addEventListener('click', () => {
    if (saved.has(row.url)) {
      saved.delete(row.url);
    } else {
      saved.set(row.url, {title: row.title, employer: row.employer, applicationUrl: row.applicationUrl});
    }
    saveChanges();
    filter();
  });
}
mode.addEventListener('change', filter);
locationFilter.addEventListener('change', filter);
onlySaved.addEventListener('change', filter);
query.addEventListener('input', filter);
sort?.addEventListener('change', reorder);
window.addEventListener('storage', event => {
  if (event.key !== storageKey) return;
  try {
    saved = new Map(JSON.parse(event.newValue || '[]')
      .filter(([key, job]) => safeUrl(key) && job && typeof job.title === 'string'));
    filter();
  } catch {
    storageMessage.textContent = 'Sparlistan kunde inte läsas från den här webbläsaren.';
  }
});
reorder();
filter();
