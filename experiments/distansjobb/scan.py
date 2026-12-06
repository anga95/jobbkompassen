#!/usr/bin/env python3
"""Lokalt försök för svenska test- och utvecklarjobb med distansmöjlighet."""

import argparse
from dataclasses import asdict, dataclass
from datetime import datetime
from html import escape, unescape
from html.parser import HTMLParser
import json
from pathlib import Path
import re
import sys
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qsl, urlencode, urljoin, urlsplit, urlunsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener
from zoneinfo import ZoneInfo

SWEDEN = "i46j_HmG_v64"
IT = "apaJ_2ja_LuF"
GROUPS = {
    "DJh5_yyF_hEM": "Utveckling",
    "Q5DF_juj_8do": "Utveckling",
    "D9SL_mtn_vGM": "Test och QA",
}
AF_SEARCH = "https://jobsearch.api.jobtechdev.se/search"
JOB_LINKS = "https://links.api.jobtechdev.se/joblinks"
SAAB_JOBS = "https://www.saab.com/career/job-opportunities?country=Sweden"
CAREERS = {
    "Nordnet": "https://career.nordnetab.com/jobs",
    "Svenska Spel": "https://career.svenskaspel.se/jobs",
}
STOCKHOLM = ZoneInfo("Europe/Stockholm")
PAGE_SIZE = 100
MAX_OFFSET = 2000
MODE_KEYS = {
    "hybrid": "Hybrid", "hybridarbete": "Hybrid", "hybrid remote": "Hybrid",
    "delvis distans": "Hybrid", "delvis på distans": "Hybrid",
    "remote": "Distans", "fully remote": "Distans", "distansarbete": "Distans",
    "på distans": "Distans", "helt på distans": "Distans",
}
ON_SITE = {"på plats", "onsite", "on-site", "on site", "kontorsarbete"}
MODE_ORDER = {"Distans": 0, "Hybrid": 1, "Distans möjlig": 2}
UNCONFIRMED = "Distans ej bekräftad"

TEST_TITLE = re.compile(
    r"\b(?:systemtestar\w*|mjukvarutestar\w*|testautomatiser\w*|testutveckl\w*|testledar\w*|testar\w*|"
    r"testingenjör\w*|(?:system |software )?tester|"
    r"test\s*(?:engineer|analyst|automation|manager|lead|specialist|developer|development)|software testing|"
    r"quality assurance|quality engineer|qa|sdet|verification engineer|verifieringsingenjör)\b", re.I)
DEV_TITLE = re.compile(
    r"\b(?:systemutveckl\w*|mjukvaruutveckl\w*|programvaruutveckl\w*|webbutveckl\w*|apputveckl\w*|"
    r"applikationsutveckl\w*|mobilutveckl\w*|spelutveckl\w*|backendutveckl\w*|frontendutveckl\w*|"
    r"fullstackutveckl\w*|javautveckl\w*|pythonutveckl\w*|bi[- ]utveckl\w*|datautveckl\w*|"
    r"(?:software|system(?:s)?|backend|back.end|frontend|front.end|full.stack|app|mobile|web|data|"
    r"platform|embedded|cloud|python|java|bi|c#|\.net)[ -](?:engineer|developer|utvecklare)\w*|"
    r"devops|programmerar\w*|programmer|utvecklare)\b", re.I)
NON_SOFTWARE_TITLE = re.compile(
    r"\b(?:verksamhets?|organisations?|fastighets?|ledarskaps?|kompetens|affärs?|produkt|pedagogisk)"
    r"[ -]+utvecklare\b", re.I)
NON_SOFTWARE_TEST = re.compile(r"\b(?:laboratori\w*|laboratory|livsmedel|clinical|klinisk\w*)\b", re.I)
DENIAL = re.compile(
    r"\b(?:ingen möjlighet till (?:distansarbete|hybridarbete)|"
    r"(?:distansarbete|hybridarbete|arbete på distans)\s+(?:(?:är|erbjuds)\s+)?inte\b|"
    r"inte (?:möjligt|möjlighet) att (?:arbeta|jobba) (?:på distans|hemifrån)|"
    r"no (?:working from home|remote work|hybrid work|remote option\w*)|"
    r"(?:remote|hybrid) work (?:is )?not (?:possible|available|offered|allowed)|"
    r"remote work (?:is )?not an option)\b", re.I)
CONTEXT = re.compile(
    r"\b(?:intervju\w*|interview\w*|kundmöte\w*|kund\w* arbetar|remote access|remote desktop|"
    r"felsök\w* på distans|support på distans|hybridmoln)\b", re.I)
LIMITED_REMOTE = re.compile(
    r"\b(?:inte (?:helt|enbart) (?:på distans|hemifrån)|(?:not|no) (?:a )?fully remote|"
    r"(?:full|fully remote) (?:work )?(?:is )?not (?:allowed|possible|available)|"
    r"beroende på (?:uppdrag|projekt|kund)|depending on (?:the )?(?:assignment|project|client))\b", re.I)
FULL_REMOTE = re.compile(
    r"\b(?:fully remote|100\s*%\s*(?:remote|på distans|distans)|"
    r"(?:helt|enbart) (?:på distans|hemifrån)|fullt distansarbete|distans på heltid|"
    r"remote.first|(?:the role|the position|this role|this position) is remote)\b", re.I)
HYBRID = re.compile(
    r"\b(?:hybridarbete|hybridarbetsplats|hybridarbetsmodell|hybridlösning|hybridupplägg|hybridmodell|"
    r"hybrid(?:\s+|[-–])(?:work(?:ing|place)?|roll|role|jobb|job|position|model|setup|"
    r"schedule|arrangement|arbetsmodell)|arbeta\w* hybrid|jobba\w* hybrid)\b", re.I)
AVAILABLE = re.compile(
    r"\b(?:möjlighet att (?:arbeta|jobba)(?: [\w–-]+){0,3} (?:på distans|hemifrån)|"
    r"möjlighet till (?:visst |flexibelt |delvis )?distansarbete|"
    r"(?:kan|får) (?:arbeta|jobba) (?:på distans|hemifrån)|"
    r"(?:delvis|arbete|jobba) (?:på distans|hemifrån)|"
    r"(?:offer\w*|allow\w*) (?:flexible |some |partial )?(?:remote work|working from home)|"
    r"(?:option|opportunity|possibility) (?:to work remotely|to work from home|for remote work)|"
    r"(?:work(?:ing)? from home|remote work) (?:is )?(?:possible|available|allowed|offered))\b", re.I)


@dataclass(frozen=True)
class Job:
    title: str
    employer: str
    locations: tuple[str, ...]
    role: str
    mode: str
    evidence: str
    published: str
    deadline: str
    source: str
    url: str
    application_url: str | None = None
    description: str = ""
    source_id: str = ""


SOURCE_HOSTS = {urlsplit(url).hostname for url in (AF_SEARCH, JOB_LINKS, SAAB_JOBS, *CAREERS.values())}


def allowed_source(url):
    parts = urlsplit(url)
    return (parts.scheme == "https" and parts.netloc.lower() in SOURCE_HOSTS)


class SourceRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if not allowed_source(newurl):
            raise URLError("Oväntad omdirigering från annonskällan")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


SOURCE_OPENER = build_opener(SourceRedirect)


def fetch(url):
    if not allowed_source(url):
        raise URLError("Oväntad adress till annonskälla")
    with SOURCE_OPENER.open(Request(url, headers={"User-Agent": "Jobbkompassen/1.0"}), timeout=15) as response:
        return response.read().decode("utf-8")


def clean(text):
    return " ".join((text or "").split())


def role_of(title, group=None):
    if NON_SOFTWARE_TITLE.search(title) or NON_SOFTWARE_TEST.search(title):
        return None
    if TEST_TITLE.search(title):
        return "Test och QA"
    if DEV_TITLE.search(title):
        return "Utveckling"
    return GROUPS.get(group)


def work_mode(label, text):
    label = clean(label)
    key = label.casefold()
    if key in MODE_KEYS:
        return MODE_KEYS[key], f"Annonsens arbetsform: {label}."
    if key in ON_SITE:
        return None

    excerpts = [clean(part) for part in re.split(r"\n+|(?<=[.!?;])\s+", text or "")]
    candidates = []
    for excerpt in excerpts:
        if not excerpt or DENIAL.search(excerpt) or CONTEXT.search(excerpt):
            continue
        for regex, mode in ((FULL_REMOTE, "Distans"), (HYBRID, "Hybrid"), (AVAILABLE, "Distans möjlig")):
            match = regex.search(excerpt)
            if match:
                if mode == "Distans" and LIMITED_REMOTE.search(excerpt):
                    continue
                start = max(0, match.start() - 115)
                end = min(len(excerpt), match.end() + 115)
                quote = ("…" if start else "") + excerpt[start:end] + ("…" if end < len(excerpt) else "")
                candidates.append((MODE_ORDER[mode], mode, quote))
                break
    if any(DENIAL.search(excerpt) for excerpt in excerpts) or not candidates:
        return None
    _, mode, evidence = min(candidates, key=lambda match: match[0])
    return mode, evidence


def swedish_locations(addresses):
    locations = []
    is_sweden = False
    for address in addresses:
        if not isinstance(address, dict):
            continue
        country = address.get("addressCountry") or address.get("country") or address.get("country_code")
        if isinstance(country, dict):
            country = country.get("name")
        if (str(country or "").casefold() not in {"se", "swe", "sverige", "sweden", "199"}
                and address.get("country_concept_id") != SWEDEN):
            continue
        is_sweden = True
        location = address.get("addressLocality") or address.get("municipality") or address.get("city") or address.get("region")
        if location and location not in locations:
            locations.append(location)
    return tuple(locations or ["Sverige"]) if is_sweden else ()


def web_url(url, keep_fragment=False):
    if not isinstance(url, str):
        return None
    try:
        parts = urlsplit(url)
        if parts.scheme != "https" or not parts.hostname or parts.username is not None:
            return None
        return urlunsplit(parts if keep_fragment else parts._replace(fragment=""))
    except ValueError:
        return None


def active(deadline, now):
    if not deadline:
        return True
    try:
        if len(deadline) == 10:
            return datetime.fromisoformat(deadline).date() >= now.date()
        end = datetime.fromisoformat(deadline)
        if end.tzinfo is None:
            end = end.replace(tzinfo=STOCKHOLM)
        return end >= now
    except (TypeError, ValueError):
        return True


def pages(endpoint, params, warnings, get=fetch):
    total = None
    for offset in range(0, MAX_OFFSET + 1, PAGE_SIZE):
        url = f"{endpoint}?{urlencode({**params, 'limit': PAGE_SIZE, 'offset': offset})}"
        data = json.loads(get(url))
        hits = data["hits"]
        if not isinstance(hits, list):
            raise ValueError("annonslistan har ett oväntat format")
        if total is None:
            total = data["total"]["value"]
            if total > MAX_OFFSET + PAGE_SIZE:
                warnings.append(f"API:ets sidgräns begränsade en sökning med {total} träffar.")
        yield from hits
        if not hits or offset + len(hits) >= total:
            return


def af_queries(endpoint):
    sort = "id" if endpoint == AF_SEARCH else "pubdate-desc"
    common = {"country": SWEDEN, "sort": sort}
    for group in GROUPS:
        yield {**common, "occupation-group": group}
    if endpoint == AF_SEARCH:
        yield {**common, "occupation-field": IT, "remote": "true",
               "q": "utvecklare developer testare testledare QA SDET DevOps"}


def af_jobs(endpoint, source, now, status):
    seen = set()
    for query in af_queries(endpoint):
        try:
            for entry in pages(endpoint, query, status["warnings"]):
                ad_id = entry.get("id")
                if not ad_id or ad_id in seen:
                    continue
                seen.add(ad_id)
                status["read"] += 1
                title = clean(entry.get("headline"))
                role = role_of(title, (entry.get("occupation_group") or {}).get("concept_id"))
                addresses = entry.get("workplace_addresses") or [entry.get("workplace_address")]
                locations = swedish_locations(addresses)
                deadline = entry.get("application_deadline") or ""
                if not title or not role or not locations or entry.get("removed") or not active(deadline, now):
                    continue
                urls = [entry.get("webpage_url")] + [link.get("url") for link in entry.get("source_links", [])]
                url = next((url for candidate in urls if (url := web_url(candidate))), None)
                label = (entry.get("workplace_model") or {}).get("label")
                description = (entry.get("description") or {}).get("text") or entry.get("brief")
                result = work_mode(label, description)
                if url and result:
                    status["matched"] += 1
                    details = entry.get("application_details") or {}
                    application = web_url(details.get("url"), keep_fragment=True) if endpoint == AF_SEARCH else None
                    yield Job(title, clean((entry.get("employer") or {}).get("name")), locations, role,
                              *result, entry.get("publication_date") or "", deadline, source, url,
                              application_url=application if application != url else None,
                              description=(description or "")[:6000], source_id=str(ad_id))
        except (URLError, OSError, ValueError, KeyError) as error:
            status["warnings"].append(f"En sökning avbröts: {error}")


class CareerHTML(HTMLParser):
    def __init__(self):
        super().__init__()
        self.in_list = False
        self.found_list = False
        self.in_card = False
        self.link = None
        self.in_link = False
        self.title = []
        self.details = []
        self.cards = []
        self.next_pages = []
        self.script = None
        self.postings = []

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if tag == "script" and attrs.get("type") == "application/ld+json":
            self.script = []
        if tag == "ul" and attrs.get("id") == "jobs_list_container":
            self.in_list = self.found_list = True
        if tag == "li" and self.in_list:
            self.in_card = True
            self.link, self.title, self.details = None, [], []
        if tag == "a":
            href = attrs.get("href", "")
            if (attrs.get("rel", "").split() == ["next"] or attrs.get("aria-label") in {"Nästa", "Next"}) and href:
                self.next_pages.append(href)
            if self.in_card and not self.link and re.match(r"/jobs/\d+", urlsplit(href).path):
                self.link = href
                self.in_link = True

    def handle_data(self, data):
        if self.script is not None:
            self.script.append(data)
        if self.in_card and self.link:
            (self.title if self.in_link else self.details).append(data)

    def handle_endtag(self, tag):
        if tag == "script" and self.script is not None:
            try:
                value = json.loads("".join(self.script))
                if isinstance(value, dict) and value.get("@type") == "JobPosting":
                    self.postings.append(value)
            except ValueError:
                pass
            self.script = None
        elif tag == "a":
            self.in_link = False
        elif tag == "li" and self.in_card:
            if self.link:
                self.cards.append((self.link, clean("".join(self.title)), clean("".join(self.details))))
            self.in_card = self.in_link = False
        elif tag == "ul":
            self.in_list = False


def career_jobs(source, start, now, status, get=fetch):
    host = urlsplit(start).hostname
    todo, visited, seen = [start], set(), set()
    while todo:
        page_url = todo.pop(0)
        if page_url in visited:
            continue
        if len(visited) >= 30:
            status["warnings"].append("Karriärsidans paginering avbröts efter 30 sidor.")
            return
        visited.add(page_url)
        page = CareerHTML()
        html = get(page_url)
        page.feed(html)
        if not page.found_list and not re.search(r"Inga matchande jobb|No (?:matching )?jobs", html, re.I):
            raise ValueError("karriärsidans annonslista saknas")
        for href in page.next_pages:
            candidate = web_url(urljoin(page_url, href))
            if candidate and urlsplit(candidate).hostname == host and urlsplit(candidate).path == "/jobs":
                todo.append(candidate)
        for href, title, details in page.cards:
            url = web_url(urljoin(page_url, href))
            if not url or urlsplit(url).hostname != host:
                continue
            parts = urlsplit(url)
            match = re.fullmatch(r"/jobs/(\d+)(?:-[^/]+)?/?", parts.path)
            if not match or match[1] in seen:
                continue
            seen.add(match[1])
            status["read"] += 1
            role = role_of(title)
            if not title or not role:
                continue
            url = urlunsplit(parts._replace(query=""))
            try:
                detail = CareerHTML()
                detail.feed(get(url))
                posting = next((item for item in detail.postings
                                if str((item.get("identifier") or {}).get("value")) == match[1]), None)
                if posting is None:
                    status["warnings"].append(f"Annonsens strukturerade uppgifter saknas: {url}")
                    continue
                places = posting.get("jobLocation") or []
                if isinstance(places, dict):
                    places = [places]
                locations = swedish_locations([place.get("address") or {} for place in places])
                deadline = posting.get("validThrough") or ""
                if not locations or not active(deadline, now):
                    continue
                label = details.split("·")[-1].strip() if "·" in details else ""
                if label.casefold() not in MODE_KEYS and label.casefold() not in ON_SITE and posting.get("jobLocationType") == "TELECOMMUTE":
                    label = "Fully remote"
                body = re.sub(r"</(?:p|li|h[1-6])>", "\n", posting.get("description") or "", flags=re.I)
                body = unescape(re.sub(r"<[^>]+>", " ", body))
                result = work_mode(label, body)
                if result:
                    status["matched"] += 1
                    yield Job(title, source, locations, role, *result, posting.get("datePosted") or "",
                              deadline, source, url, description=body[:6000], source_id=match[1])
            except HTTPError as error:
                if error.code not in (404, 410):
                    status["warnings"].append(f"En annons kunde inte läsas: {error}")
            except (URLError, OSError, ValueError, TypeError) as error:
                status["warnings"].append(f"En annons kunde inte läsas: {error}")


class SaabHTML(HTMLParser):
    """Läs listkort och annonstext från Saabs serverrenderade karriärsidor."""

    def __init__(self):
        super().__init__()
        self.sweden = False
        self.rows = []
        self.body = []
        self.locations = []
        self.depth = 0
        self.card = None
        self.card_depth = None
        self.body_depth = None
        self.header_depth = None
        self.field = None
        self.field_depth = None

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        classes = set(attrs.get("class", "").split())
        if tag == "option" and attrs.get("value") == "Sweden" and "selected" in attrs:
            self.sweden = True
        if tag == "div":
            self.depth += 1
            if "item" in classes and self.card is None:
                self.card = {"url": "", "title": [], "location": [], "deadline": []}
                self.card_depth = self.depth
            if "article-mainbody" in classes:
                self.body_depth = self.depth
            if "details" in classes:
                self.header_depth = self.depth
            if self.card is not None and ("location" in classes or "item-listing__job-end-date" in classes):
                self.field = "location" if "location" in classes else "deadline"
                self.field_depth = self.depth
            elif self.header_depth is not None and "location" in classes:
                self.field = "detail_location"
                self.field_depth = self.depth
        if tag == "a" and self.card is not None and attrs.get("href", "").startswith("/career/job-opportunities/"):
            self.card["url"] = attrs["href"]
            self.field = "title"

    def handle_data(self, data):
        if self.body_depth is not None:
            self.body.append(data)
        if self.field == "detail_location":
            self.locations.append(data)
        elif self.field is not None and self.card is not None:
            self.card[self.field].append(data)

    def handle_endtag(self, tag):
        if tag in {"p", "h2", "h3", "li"} and self.body_depth is not None:
            self.body.append("\n")
        if tag == "a" and self.field == "title":
            self.field = None
        if tag == "div":
            if self.card_depth == self.depth:
                if self.card["url"]:
                    self.rows.append(self.card)
                self.card = self.card_depth = None
            if self.body_depth == self.depth:
                self.body_depth = None
            if self.header_depth == self.depth:
                self.header_depth = None
            if self.field_depth == self.depth:
                self.field = self.field_depth = None
            self.depth -= 1


def saab_jobs(now, status, get=fetch):
    listing = SaabHTML()
    listing.feed(get(SAAB_JOBS))
    if not listing.sweden or not listing.rows:
        raise ValueError("Saabs svenska annonslista saknas")
    seen = set()
    for card in listing.rows:
        url = urljoin(SAAB_JOBS, card["url"])
        if url in seen:
            continue
        seen.add(url)
        status["read"] += 1
        title = clean("".join(card["title"]).replace("\ufeff", ""))
        role = role_of(title)
        if not role:
            continue
        raw_date = clean("".join(card["deadline"]))
        try:
            deadline = datetime.strptime(raw_date, "%d %B %Y").date().isoformat() if raw_date else ""
        except ValueError:
            status["warnings"].append(f"Sista ansökningsdag kunde inte läsas: {url}")
            continue
        if not active(deadline, now):
            continue
        try:
            detail = SaabHTML()
            detail.feed(get(url))
        except HTTPError as error:
            if error.code not in (404, 410):
                status["warnings"].append(f"En Saab-annons kunde inte läsas: {error}")
            continue
        except (URLError, OSError, ValueError) as error:
            status["warnings"].append(f"En Saab-annons kunde inte läsas: {error}")
            continue
        if not detail.body:
            status["warnings"].append(f"Annonstexten saknas: {url}")
            continue
        body = "".join(detail.body)
        result = work_mode(None, body)
        if result:
            status["matched"] += 1
        else:
            result = UNCONFIRMED, "Ingen tydlig uppgift om distans eller hybrid hittades i annonsen."
        placement = clean("".join(detail.locations)) or clean("".join(card["location"]))
        locations = tuple(dict.fromkeys(place.strip() for place in placement.split(",") if place.strip()))
        if not locations or locations == ("Multiple Locations",):
            locations = ("Flera orter",) if locations else ("Sverige",)
        yield Job(title, "Saab", locations, role, *result, "", deadline, "Saab", url, description=body[:6000],
                  source_id=urlsplit(url).path.rstrip("/"))


def unique_jobs(jobs):
    seen_urls, first_sources, output = set(), {}, []
    # En annons med belagd distans får företräde om en annan källa saknar uppgiften.
    for job in sorted(jobs, key=lambda item: item.mode == UNCONFIRMED):
        parts = urlsplit(job.url)
        query = sorted((key, value) for key, value in parse_qsl(parts.query)
                       if not key.casefold().startswith("utm_") and key.casefold() not in {"gclid", "fbclid"})
        url = (parts.hostname, parts.path.rstrip("/"), tuple(query))
        fingerprint = (job.employer.casefold(), job.title.casefold(), tuple(sorted(job.locations)), job.deadline[:10])
        first_source = first_sources.get(fingerprint)
        if url in seen_urls or (job.employer and first_source and first_source != job.source):
            continue
        seen_urls.add(url)
        if job.employer:
            first_sources.setdefault(fingerprint, job.source)
        output.append(job)
    # Sortera först på titel vid lika publiceringsdatum.
    output.sort(key=lambda job: job.title.casefold())
    output.sort(key=lambda job: job.published, reverse=True)
    return output


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=Path(__file__).resolve().parent / "output")
    parser.add_argument("--json-only", action="store_true")
    args = parser.parse_args()
    now = datetime.now(STOCKHOLM)
    statuses, jobs = {}, []
    readers = {name: lambda status, name=name, url=url: career_jobs(name, url, now, status)
               for name, url in CAREERS.items()}
    readers["Saab"] = lambda status: saab_jobs(now, status)
    readers["Platsbanken"] = lambda status: af_jobs(AF_SEARCH, "Platsbanken", now, status)
    readers["JobAd Links"] = lambda status: af_jobs(JOB_LINKS, "JobAd Links", now, status)
    for name, read in readers.items():
        status = statuses[name] = {"read": 0, "matched": 0, "warnings": []}
        try:
            jobs.extend(read(status))
        except (URLError, OSError, ValueError, KeyError) as error:
            status["warnings"].append(str(error))
        print(f"{name}: {status['read']} granskade, {status['matched']} med distanssignal", file=sys.stderr)
        for warning in status["warnings"]:
            print(f"  {warning}", file=sys.stderr)
    jobs = unique_jobs(jobs)
    data = {"generatedAt": now.isoformat(timespec="seconds"), "sources": statuses, "jobs": [asdict(job) for job in jobs]}
    if args.json_only:
        print(json.dumps(data, ensure_ascii=False))
        return 0
    args.output.mkdir(parents=True, exist_ok=True)
    (args.output / "jobs.json").write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (args.output / "index.html").write_text(report(data), encoding="utf-8")
    unconfirmed = sum(job.mode == UNCONFIRMED for job in jobs)
    print(f"{len(jobs) - unconfirmed} unika träffar med distanssignal, {unconfirmed} Saab-jobb med obekräftad distans.")
    print(f"Rapport: {args.output / 'index.html'}")
    return 1 if any(status["warnings"] for status in statuses.values()) else 0


def report(data):
    rows = []
    ranking = data.get("ranking")
    order_control = ("<label>Sortera <select id=\"sort\"><option value=\"score\">Bäst match</option>"
                     "<option value=\"recent\">Senast publicerade</option></select></label>") if ranking else ""
    ranking_status = (f"<p>Strata bedömde {ranking['scored']} av {ranking['total']} jobb. "
                      "Poängen visar matchning mot CV:t.</p>") if ranking else ""
    score_heading = "<th>Strata</th>" if ranking else ""
    unconfirmed = sum(job["mode"] == UNCONFIRMED for job in data["jobs"])
    locations = sorted({location for job in data["jobs"] for location in job["locations"]},
                       key=lambda value: value.casefold().translate(str.maketrans("åäö", "{|}")))
    location_options = "".join(f'<option value="{escape(location)}">{escape(location)}</option>'
                               for location in locations)
    for job in data["jobs"]:
        safe = {key: escape(str(job[key] or "")) for key in (
            "title", "employer", "role", "mode", "evidence", "source", "url")}
        location = escape(", ".join(job["locations"]))
        location_data = escape(json.dumps(job["locations"], ensure_ascii=False))
        application_url = web_url(job.get("application_url"), keep_fragment=True)
        apply = (f'<a class="apply" href="{escape(application_url)}" aria-label="Ansök: {safe["title"]}">'
                 "Ansök hos arbetsgivaren ↗</a>") if job["source"] == "Platsbanken" and application_url else ""
        date = escape(job["published"][:10] or "–")
        deadline = escape(job["deadline"][:10] or "–")
        score = job.get("fit_score")
        score_data = score if type(score) is int and 0 <= score <= 100 else ""
        score_cell = ""
        if ranking:
            if score_data == "":
                score_cell = "<td>Ej bedömd</td>"
            else:
                reason = escape(job.get("fit_reason") or "")
                gap = escape(job.get("fit_gap") or "")
                score_cell = f'<td class="score"><strong>{score_data}/100</strong><br>{reason}'
                if gap:
                    score_cell += f"<br><small>{gap}</small>"
                score_cell += "</td>"
        rows.append(f"""<tr data-locations="{location_data}" data-url="{safe['url']}"
          data-employer="{safe['employer']}" data-score="{score_data}"><td>
          <a href="{safe['url']}">{safe['title']}</a><br>{safe['employer']}{apply}
          <button type="button" class="save-job" aria-pressed="false">Spara</button></td>
          <td>{safe['role']}</td><td>{location}</td><td data-mode="{safe['mode']}">{safe['mode']}</td>
          <td>{safe['evidence']}</td>{score_cell}<td>{date}</td><td>{deadline}</td><td>{safe['source']}</td></tr>""")
    sources = []
    for name, status in data["sources"].items():
        warnings = "".join("<li>" + escape(warning) + "</li>" for warning in status["warnings"])
        sources.append(f"<li>{escape(name)} · {status['read']} lästa, {status['matched']} med distanssignal"
                       + (f"<ul>{warnings}</ul>" if warnings else "") + "</li>")
    return f"""<!doctype html>
<html lang="sv"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Test- och utvecklarjobb med distansmöjlighet</title>
<style>
:root{{color-scheme:dark;--page:#11161d;--panel:#19212b;--raised:#222e3b;--line:#354353;--text:#edf2f7;--muted:#b7c5d4;--link:#9bcbff}}
body{{margin:2rem auto;max-width:86rem;padding:0 1rem 2rem;font:1rem/1.5 system-ui,sans-serif;color:var(--text);background:var(--page)}}
h1{{line-height:1.15;max-width:36rem}} a{{color:var(--link)}} a:hover{{text-decoration-thickness:2px}}
summary{{cursor:pointer}} .table{{overflow-x:auto;background:var(--panel);border:1px solid var(--line);border-radius:.5rem}}
table{{border-collapse:collapse;width:100%}} th,td{{padding:.7rem .8rem;text-align:left;vertical-align:top;border-bottom:1px solid var(--line)}}
th{{background:var(--raised);white-space:nowrap}} tbody tr:last-child td{{border-bottom:0}}
td:first-child{{min-width:12rem}} tr:hover td{{background:var(--raised)}} .apply{{display:block;margin-top:.25rem;font-size:.88rem}}
.controls{{display:flex;gap:.8rem 1.15rem;flex-wrap:wrap;align-items:end;margin:1.25rem 0}}
.controls label{{display:grid;gap:.25rem;font-size:.88rem;color:var(--muted)}} #count{{font-size:.88rem;color:var(--muted)}}
input,select,button{{font:inherit;color:var(--text);background:var(--panel);border:1px solid var(--line);border-radius:.35rem;padding:.4rem .55rem;max-width:100%}}
button{{cursor:pointer}} .save-job{{display:block;margin-top:.45rem;font-size:.88rem}}
.save-job[aria-pressed=true]{{background:#253b4d;color:#bbdeff}}
.controls .checkbox{{display:flex;align-items:center;gap:.35rem;padding-bottom:.4rem}} input[type=checkbox]{{accent-color:var(--link)}}
.score{{min-width:12rem}} .score small,#storage-message{{color:var(--muted)}} [hidden]{{display:none!important}}
:focus-visible{{outline:2px solid var(--link);outline-offset:2px}} [data-mode]{{font-weight:650}}
</style></head><body>
<h1>Test- och utvecklarjobb med distansmöjlighet</h1>
<p>{len(rows) - unconfirmed} träffar med distanssignal · {escape(data['generatedAt'].replace('T',' '))}</p>
{ranking_status}
<details><summary>Källor och täckning</summary><ul>{''.join(sources)}</ul>
<p>Externa utdrag kan sakna detaljer eller ligga efter originalet. Hybrid kan innebära kontorsdagar.</p></details>
<div class="controls"><label>Arbetsform <select id="mode"><option value="">Distans och hybrid</option>
<option>Distans</option><option>Hybrid</option><option>Distans möjlig</option>
{f'<option value="{UNCONFIRMED}">Saab · distans ej bekräftad ({unconfirmed})</option>' if unconfirmed else ''}</select></label>
<label>Arbetsort <select id="location"><option value="">Alla orter</option>{location_options}</select></label>
<label>Sök i listan <input id="query" type="search"></label>{order_control}
<label class="checkbox"><input id="saved-only" type="checkbox"> Visa bara sparade</label>
<span id="count" role="status"></span></div>
<p id="storage-message" role="status"></p>
<div class="table"><table><thead><tr><th>Jobb</th><th>Område</th><th>Ort</th><th>Arbetsform</th>
<th>Stöd i annonsen</th>{score_heading}<th>Publicerad</th><th>Sista dag</th><th>Källa</th></tr></thead>
<tbody>{''.join(rows)}</tbody></table></div>
<section id="saved-archive" hidden><h2>Sparade från tidigare sökningar</h2><ul></ul></section>
<script>{Path(__file__).with_name("report.js").read_text(encoding="utf-8")}</script></body></html>"""


if __name__ == "__main__":
    sys.exit(main())
