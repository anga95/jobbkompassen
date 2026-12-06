package se.andreas.jobbkompassen;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class SvenskaSpelDigestTest {
    private static final String SITE = "https://career.svenskaspel.se";
    private static final String STRATA = "http://strata.example/v1";
    private static final String LIST = """
            <div data-blocks--jobs-target="jobsListContainer">
              <ul id="jobs_list_container">
                <li><a href="/jobs/101-butiksarbete">Butiksarbete</a></li>
                <li><a href="/jobs/102-javautvecklare">Javautvecklare</a><div>Tech · Stockholm · Hybridarbete</div></li>
                <li><a href="/jobs/102-javautvecklare?ref=duplicate">Dubblett</a></li>
              </ul>
            </div>
            <a href="/jobs/103-external-list">Länk utanför annonslistan</a>
            """;

    @TempDir Path cache;

    @Test
    void assessesActiveAdsRegardlessOfAgeAndReusesPositiveAndNegativeResultsInANewRun() throws Exception {
        var website = RestClient.builder();
        var site = MockRestServiceServer.bindTo(website).build();
        site.expect(requestTo(SvenskaSpelJobs.JOBS)).andRespond(withSuccess(LIST, MediaType.TEXT_HTML));
        site.expect(requestTo(SITE + "/jobs/101-butiksarbete")).andRespond(detail("101", "Sälj varor i butik."));
        site.expect(requestTo(SITE + "/jobs/102-javautvecklare")).andRespond(detail("102", "Bygg API:er i Java."));
        site.expect(requestTo(SvenskaSpelJobs.JOBS)).andRespond(withSuccess(
                LIST.replace("/jobs/102-javautvecklare", "/jobs/102-utvecklare"), MediaType.TEXT_HTML));

        var strata = RestClient.builder().baseUrl(STRATA);
        var model = MockRestServiceServer.bindTo(strata).build();
        model.expect(requestTo(STRATA + "/models")).andRespond(withSuccess(
                "{\"data\":[{\"id\":\"lokal-modell\"}]}", MediaType.APPLICATION_JSON));
        model.expect(requestTo(STRATA + "/chat/completions"))
                .andExpect(jsonPath("$.messages[1].content", containsString("Sälj varor i butik.")))
                .andRespond(assessment(false, "Rollen är inriktad på försäljning."));
        model.expect(requestTo(STRATA + "/chat/completions"))
                .andExpect(jsonPath("$.messages[1].content", containsString("Stockholm · Hybridarbete")))
                .andExpect(jsonPath("$.messages[1].content", containsString("Bygg API:er i Java.")))
                .andRespond(assessment(true, "Java och API-utveckling passar."));

        var career = new SvenskaSpelJobs(website.build());
        try (var ranker = new StrataJobRanker(strata.build(), "Java och API-utveckling")) {
            var messages = new SvenskaSpelDigest(career, cache, ranker).messages();
            assertThat(messages).singleElement().asString()
                    .startsWith("Svenska Spel · aktuella jobb\n\nJavautvecklare\nTech · Stockholm · Hybridarbete")
                    .contains("Passar · Java och API-utveckling passar.",
                            "Svag match · Rollen är inriktad på försäljning.")
                    .doesNotContain("Dubblett", "Länk utanför annonslistan");
        }
        try (var ranker = new StrataJobRanker(strata.build(), "Java och API-utveckling")) {
            assertThat(new SvenskaSpelDigest(career, cache, ranker).messages()).singleElement().asString()
                    .contains("/jobs/102-utvecklare", "Passar · Java och API-utveckling passar.", "Svag match");
        }
        site.verify();
        model.verify();
    }

    @Test
    void keepsTheSvenskaSpelSectionWhenJobSearchFails() {
        var website = RestClient.builder();
        var site = MockRestServiceServer.bindTo(website).build();
        site.expect(requestTo(SvenskaSpelJobs.JOBS)).andRespond(withSuccess(LIST, MediaType.TEXT_HTML));
        var jobSearch = RestClient.builder().baseUrl("https://jobsearch.example");
        var source = MockRestServiceServer.bindTo(jobSearch).build();
        source.expect(requestTo("https://jobsearch.example/search?municipality=Ft9P_E8F_VLJ&resdet=brief&sort=id&limit=100&offset=0"))
                .andRespond(withServerError());
        try (var digest = new GotlandJobDigest(new JobSearchClient(jobSearch.build()), null,
                new SvenskaSpelDigest(new SvenskaSpelJobs(website.build()), cache, null))) {
            var messages = digest.messages(Instant.parse("2026-11-22T07:00:00Z"));
            assertThat(messages).hasSize(2);
            assertThat(messages.get(0)).contains("Kunde inte läsa annonser från Platsbanken");
            assertThat(messages.get(1)).contains("Svenska Spel", "Butiksarbete", "Bedömning saknas");
        }
        site.verify();
        source.verify();
    }

    private static org.springframework.test.web.client.ResponseCreator detail(String id, String description) {
        return withSuccess("""
                <script type="application/ld+json">
                  {"@type":"JobPosting","identifier":{"value":"%s"},"datePosted":"2026-10-01",
                   "description":"<p>%s</p>"}
                </script>
                """.formatted(id, description), MediaType.TEXT_HTML);
    }

    private static org.springframework.test.web.client.ResponseCreator assessment(boolean matches, String reason) {
        var json = new ObjectMapper();
        String content = json.createObjectNode().put("passar", matches).put("motivering", reason).toString();
        var response = json.createObjectNode();
        response.putArray("choices").addObject().put("finish_reason", "stop")
                .putObject("message").put("content", content);
        return withSuccess(response.toString(), MediaType.APPLICATION_JSON);
    }
}
