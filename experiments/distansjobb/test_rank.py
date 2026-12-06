import argparse
import json
import unittest

from rank import StrataRequestError, assess, key_for, local_strata_url, parse_scores, prompt_for


def reply(results):
    return {"choices": [{"finish_reason": "stop", "message": {"content": json.dumps({"results": results})}}]}


class RankingTest(unittest.TestCase):
    def test_results_use_ids_and_require_complete_valid_scores(self):
        first = {"id": 1, "score": 72, "reason": "Erfarenhet av Java.", "gap": ""}
        second = {"id": 2, "score": 40, "reason": "Testning styrks.", "gap": "BI saknas i CV:t."}
        scores = parse_scores(reply([second, first]), {1, 2})
        self.assertEqual(scores[1]["fit_score"], 72)
        self.assertEqual(scores[2]["fit_gap"], "BI saknas i CV:t.")
        for rows in ([first], [first, first], [first, dict(second, score=True)]):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                parse_scores(reply(rows), {1, 2})

    def test_broken_batch_is_retried_as_smaller_groups(self):
        requests = []

        def request(route, body):
            ads = json.loads(body["messages"][1]["content"])["annonser"]
            requests.append(len(ads))
            return reply([{"id": 1, "score": 60, "reason": "Match", "gap": ""}])

        scores = list(assess(request, "model", "Java", [{"title": "A"}, {"title": "B"}]))
        self.assertEqual(requests, [2, 1, 1])
        self.assertEqual([s["fit_score"] for s in scores], [60, 60])

    def test_cache_is_separate_for_changed_profile_model_or_requirements(self):
        ad = {"title": "Testare", "description": "Java"}
        first = key_for("model", "cv", ad)
        self.assertNotEqual(first, key_for("model", "annat cv", ad))
        self.assertNotEqual(first, key_for("model2", "cv", ad))
        self.assertNotEqual(first, key_for("model", "cv", dict(ad, description="C#")))

    def test_timeout_splits_the_batch_when_strata_is_still_reachable(self):
        requests = []

        def request(route, body=None):
            requests.append(route)
            if route == "/models":
                return {"data": [{"id": "model"}]}
            ads = json.loads(body["messages"][1]["content"])["annonser"]
            if len(ads) > 1:
                raise StrataRequestError(curl_code=28)
            return reply([{"id": 1, "score": 57, "reason": "Testvana", "gap": "Oklar erfarenhet av Java"}])

        scores = list(assess(request, "model", "Java", [{"title": "A"}, {"title": "B"}]))
        self.assertEqual(requests, ["/chat/completions", "/models", "/chat/completions", "/chat/completions"])
        self.assertEqual([score["fit_score"] for score in scores], [57, 57])

    def test_long_description_keeps_middle_requirements(self):
        source = ("Om företaget. " * 140) + "Kvalifikationer: erfarenhet av C# och automatiserade tester. " + "Om kontoret. " * 180
        excerpt = prompt_for({"description": source})["description"]
        self.assertLess(len(excerpt), 2200)
        self.assertIn("erfarenhet av C# och automatiserade tester", excerpt)

    def test_rejects_public_destinations(self):
        self.assertEqual(local_strata_url("http://192.0.2.10:8792/v1"), "http://192.0.2.10:8792/v1")
        for url in ("https://example.com:443/v1", "http://8.8.8.8:8792/v1", "http://localhost:8792/other"):
            with self.subTest(url=url), self.assertRaises(argparse.ArgumentTypeError):
                local_strata_url(url)


if __name__ == "__main__":
    unittest.main()
