package se.andreas.jobbkompassen;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class JobSearchTest {
    private static final String SEARCH = "https://jobsearch.example/search?municipality=Ft9P_E8F_VLJ"
            + "&resdet=brief&sort=id&limit=100&offset=";
    private MockRestServiceServer upstream;
    private MockMvc http;

    @BeforeEach
    void setUp() {
        var builder = RestClient.builder().baseUrl("https://jobsearch.example");
        upstream = MockRestServiceServer.bindTo(builder).build();
        http = MockMvcBuilders.standaloneSetup(new JobSearchController(new JobSearchClient(builder.build()))).build();
    }

    @Test
    void returnsOnlyGotlandAdsAcrossPagesAndClassifiesItByConceptId() throws Exception {
        upstream.expect(requestTo(SEARCH + "0")).andRespond(withSuccess("""
                {"total":{"value":101},"hits":[
                  {"id":"101","headline":"Utvecklare","employer":{"name":"Exempel AB"},
                   "publication_date":"2026-01-05T09:30:00","application_deadline":"2026-02-01T23:59:59",
                   "webpage_url":"https://example.com/101","workplace_address":{"municipality_concept_id":"Ft9P_E8F_VLJ"},
                   "occupation_field":{"concept_id":"apaJ_2ja_LuF","label":"Data/IT"}},
                  {"id":"102","headline":"På fastlandet","workplace_address":{"municipality_concept_id":"other"}}]}
                """, MediaType.APPLICATION_JSON));
        upstream.expect(requestTo(SEARCH + "100")).andRespond(withSuccess("""
                {"total":{"value":101},"hits":[
                  {"id":"101","workplace_address":{"municipality_concept_id":"Ft9P_E8F_VLJ"}},
                  {"id":"103","headline":"Det andra jobbet","webpage_url":"javascript:alert(1)",
                   "workplace_address":{"municipality_concept_id":"Ft9P_E8F_VLJ"}}]}
                """, MediaType.APPLICATION_JSON));

        http.perform(get("/api/gotland-jobs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs.length()").value(2))
                .andExpect(jsonPath("$.jobs[0].title").value("Utvecklare"))
                .andExpect(jsonPath("$.jobs[0].it").value(true))
                .andExpect(jsonPath("$.jobs[0].publicationDate").value("2026-01-05T09:30:00"))
                .andExpect(jsonPath("$.jobs[0].applicationDeadline").value("2026-02-01T23:59:59"))
                .andExpect(jsonPath("$.jobs[0].advertisementUrl").value("https://example.com/101"))
                .andExpect(jsonPath("$.jobs[1].it").value(false))
                .andExpect(jsonPath("$.jobs[1].advertisementUrl").doesNotExist())
                .andExpect(jsonPath("$.truncated").value(false));
        upstream.verify();
    }

    @Test
    void encodesSearchTextAndKeepsTheGotlandFilter() throws Exception {
        upstream.expect(requestTo(SEARCH + "0&q=C%2B%2B%20%26%20SQL"))
                .andRespond(withSuccess("""
                        {"total":{"value":0},"hits":[]}
                        """, MediaType.APPLICATION_JSON));

        http.perform(get("/api/gotland-jobs").param("q", " C++ & SQL "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs").isEmpty());
        upstream.verify();
    }

    @Test
    void reportsAnUpstreamErrorInsteadOfAnEmptyResult() throws Exception {
        upstream.expect(requestTo(SEARCH + "0")).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        http.perform(get("/api/gotland-jobs")).andExpect(status().isBadGateway());
        upstream.verify();
    }

    @Test
    void returnsOnlyThePlainTextDescriptionForAGotlandAdvertisement() throws Exception {
        upstream.expect(requestTo("https://jobsearch.example/ad/101")).andRespond(withSuccess("""
                {"id":"101","workplace_address":{"municipality_concept_id":"Ft9P_E8F_VLJ"},
                 "description":{"text":"Första stycket.\\n\\nAndra stycket.","text_formatted":"<p>HTML</p>"}}
                """, MediaType.APPLICATION_JSON));
        http.perform(get("/api/gotland-jobs/101"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.text").value("Första stycket.\n\nAndra stycket."))
                .andExpect(jsonPath("$.textFormatted").doesNotExist());
        upstream.verify();
    }

    @Test
    void hidesUnavailableAdvertisementsAndAdvertisementsOutsideGotland() throws Exception {
        upstream.expect(requestTo("https://jobsearch.example/ad/102")).andRespond(withSuccess("""
                {"id":"102","workplace_address":{"municipality_concept_id":"other"},"description":{"text":"På fastlandet"}}
                """, MediaType.APPLICATION_JSON));
        upstream.expect(requestTo("https://jobsearch.example/ad/103")).andRespond(withStatus(HttpStatus.NOT_FOUND));
        http.perform(get("/api/gotland-jobs/102")).andExpect(status().isNotFound());
        http.perform(get("/api/gotland-jobs/103")).andExpect(status().isNotFound());
        upstream.verify();
    }
}
