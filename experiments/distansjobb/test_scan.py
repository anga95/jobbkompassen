import json
import unittest
from dataclasses import asdict, replace
from datetime import datetime
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit

from scan import AF_SEARCH, SAAB_JOBS, Job, STOCKHOLM, af_jobs, career_jobs, pages, report, role_of, saab_jobs, unique_jobs, work_mode


class WorkModeTest(unittest.TestCase):
    def test_structured_mode_and_explicit_text(self):
        self.assertEqual(work_mode("Hybrid", "")[0], "Hybrid")
        self.assertEqual(work_mode("", "Vi har hybridarbete och flexibla arbetstider.")[0], "Hybrid")
        self.assertEqual(work_mode("", "Tjänsten är helt på distans.")[0], "Distans")
        self.assertEqual(work_mode("", "Möjlighet att arbeta på distans finns.")[0], "Distans möjlig")

    def test_does_not_infer_remote_from_technical_or_negative_context(self):
        for text in ("Vi erbjuder flexibla arbetstider.",
                     "Intervjun sker på distans.",
                     "Vi bygger en hybrid cloud-plattform.",
                     "Tjänsten är inte helt på distans.",
                     "Remote work is not an option.",
                     "Distansarbete är inte möjligt."):
            with self.subTest(text=text):
                self.assertIsNone(work_mode("", text))
        self.assertIsNone(work_mode("On-site", "Möjlighet att arbeta på distans i en annan roll."))

    def test_titles(self):
        self.assertEqual(role_of("DW/BI-utvecklare"), "Utveckling")
        self.assertEqual(role_of("Senior QA Engineer"), "Test och QA")
        self.assertIsNone(role_of("Verksamhets-utvecklare"))
        self.assertIsNone(role_of("Clinical Test Engineer"))


class SourceTest(unittest.TestCase):
    def test_platsbanken_keeps_the_ad_and_the_application_url(self):
        ad_url = "https://arbetsformedlingen.se/platsbanken/annonser/1234"
        apply_url = "https://example.varbi.com/se/what:job/jobID:5678/apply:1"
        entry = {
            "id": "1234", "headline": "Senior testare", "webpage_url": ad_url,
            "workplace_address": {"country": "Sverige", "municipality": "Visby"},
            "workplace_model": {"label": "Hybridarbete"}, "application_details": {"url": apply_url},
        }
        status = {"read": 0, "matched": 0, "warnings": []}
        with patch("scan.pages", return_value=[entry]):
            jobs = list(af_jobs(AF_SEARCH, "Platsbanken", datetime.now(STOCKHOLM), status))
        self.assertEqual([(job.url, job.application_url) for job in jobs], [(ad_url, apply_url)])
        html = report({"jobs": [asdict(jobs[0])], "generatedAt": "2026-11-22", "sources": {}})
        self.assertIn(f'href="{ad_url}"', html)
        self.assertIn(f'href="{apply_url}"', html)
        self.assertIn('<option value="Visby">Visby</option>', html)

    def test_saab_uses_its_swedish_list_and_classifies_each_ad(self):
        page = """
            <select name="country"><option value="Sweden" selected>Sweden</option></select>
            <div class="item"><div class="left-side"><div class="location">Linköping</div></div>
              <div class="position"><a href="/career/job-opportunities/test">System Tester</a></div>
              <div class="item-listing__job-end-date">19 December 2026</div></div>
            <div class="item"><div class="left-side"><div class="location">Solna</div></div>
              <div class="position"><a href="/career/job-opportunities/dev">Mjukvaruutvecklare</a></div>
              <div class="item-listing__job-end-date">19 December 2026</div></div>
            """
        base = "https://www.saab.com/career/job-opportunities/"
        fixtures = {SAAB_JOBS: page,
                    base + "test": '<div class="details"><div class="location">Linköping, Arboga,</div></div>'
                    '<div class="article-mainbody"><p>Vi erbjuder hybridarbete.</p></div>',
                    base + "dev": '<div class="article-mainbody"><p>Vi erbjuder flexibla arbetstider.</p></div>'
                    '<footer>Vi erbjuder hybridarbete.</footer>'}
        status = {"read": 0, "matched": 0, "warnings": []}
        jobs = list(saab_jobs(datetime(2026, 11, 22, tzinfo=STOCKHOLM), status, fixtures.__getitem__))
        self.assertEqual(status, {"read": 2, "matched": 1, "warnings": []})
        self.assertEqual([(job.title, job.mode, job.locations, job.deadline) for job in jobs],
                         [("System Tester", "Hybrid", ("Linköping", "Arboga"), "2026-12-19"),
                          ("Mjukvaruutvecklare", "Distans ej bekräftad", ("Solna",), "2026-12-19")])

    def test_career_list_checks_the_country_and_keeps_hybrid_label(self):
        base = "https://career.example/jobs"
        listing = """
            <ul id="jobs_list_container">
              <li><a href="/jobs/10-bi-utvecklare">BI-utvecklare</a><div>Finance · Stockholm · Hybrid</div></li>
              <li><a href="/jobs/11-developer">Software Developer</a><div>Engineering · Oslo · Hybrid</div></li>
            </ul>
            """
        country = lambda job_id, code, city: '<script type="application/ld+json">' + json.dumps({
            "@type": "JobPosting", "identifier": {"value": job_id},
            "jobLocation": [{"address": {"addressCountry": code, "addressLocality": city}}],
        }) + '</script>'
        fixtures = {base: listing, base + "/10-bi-utvecklare": country(10, "SE", "Stockholm"),
                    base + "/11-developer": country(11, "NO", "Oslo")}
        status = {"read": 0, "matched": 0, "warnings": []}
        jobs = list(career_jobs("Exempelbanken", base, datetime.now(STOCKHOLM), status, fixtures.__getitem__))
        self.assertEqual(status, {"read": 2, "matched": 1, "warnings": []})
        self.assertEqual([(job.title, job.mode, job.locations) for job in jobs],
                         [("BI-utvecklare", "Hybrid", ("Stockholm",))])

    def test_pagination_reads_all_reported_pages(self):
        seen = []

        def fetch(url):
            offset = int(parse_qs(urlsplit(url).query)["offset"][0])
            seen.append(offset)
            return json.dumps({"total": {"value": 101}, "hits": list(range(offset, min(offset + 100, 101)))})

        self.assertEqual(list(pages("https://example.test/search", {}, [], fetch)), list(range(101)))
        self.assertEqual(seen, [0, 100])

    def test_dedupe_removes_tracking_but_preserves_distinct_query_ids(self):
        ad = Job("Utvecklare", "Exempel AB", ("Visby",), "Utveckling", "Hybrid", "", "", "",
                 "Exempel", "https://example.test/job?jobId=42&utm_source=test")
        tracked = replace(ad, url="https://example.test/job?jobId=42")
        another = replace(ad, url="https://example.test/job?jobId=43")
        self.assertEqual(unique_jobs([ad, tracked, another]), [ad, another])


if __name__ == "__main__":
    unittest.main()
