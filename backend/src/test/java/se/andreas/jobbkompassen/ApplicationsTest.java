package se.andreas.jobbkompassen;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.datasource.url=${TEST_DB_URL:jdbc:postgresql://localhost:5433/jobbkompassen_test}")
@AutoConfigureMockMvc
@Transactional
class ApplicationsTest {
    @Autowired MockMvc http;
    @Autowired JdbcClient jdbc;

    @Test
    void savesApplicationAndReadsItBackThroughApi() throws Exception {
        http.perform(post("/api/applications").contentType("application/json").content("""
                {"title":" Testutvecklare ","employer":"Exempel AB","location":" Visby ","appliedOn":"2025-01-02",
                 "advertisementUrl":"https://example.com/job","referenceNumber":" 2025/735 ","notes":"Syntetisk testdata"}
                """))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.id").isNumber());
        http.perform(get("/api/applications"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].title").value("Testutvecklare"))
                .andExpect(jsonPath("$[0].location").value("Visby"))
                .andExpect(jsonPath("$[0].referenceNumber").value("2025/735"))
                .andExpect(jsonPath("$[0].appliedOn").value("2025-01-02"))
                .andExpect(jsonPath("$[0].advertisementUrl").value("https://example.com/job"));
    }

    @Test
    void editsApplicationAndKeepsDatedStatusHistoryWithoutDuplicateEntries() throws Exception {
        String application = """
                {"title":"Testutvecklare","employer":"Exempel AB","appliedOn":"2025-01-02"}
                """;
        String created = http.perform(post("/api/applications").contentType("application/json").content(application))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("APPLIED"))
                .andReturn().getResponse().getContentAsString();
        Number id = JsonPath.read(created, "$.id");
        String url = "/api/applications/" + id;
        String update = """
                {"title":"QA-utvecklare","employer":"Exempel AB","location":"Visby",
                 "appliedOn":"2025-01-02","notes":"Bokad intervju","status":"INTERVIEW","referenceNumber":"QA-42"}
                """;
        http.perform(put(url).contentType("application/json").content(update))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("INTERVIEW"));
        http.perform(put(url).contentType("application/json").content(update))
                .andExpect(status().isOk());
        http.perform(put(url).contentType("application/json").content(update.replace("INTERVIEW", "IN_PROGRESS")))
                .andExpect(status().isOk());
        http.perform(get("/api/applications"))
                .andExpect(jsonPath("$[0].title").value("QA-utvecklare"))
                .andExpect(jsonPath("$[0].location").value("Visby"))
                .andExpect(jsonPath("$[0].notes").value("Bokad intervju"))
                .andExpect(jsonPath("$[0].referenceNumber").value("QA-42"))
                .andExpect(jsonPath("$[0].status").value("IN_PROGRESS"));
        http.perform(get(url + "/history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$[1].status").value("INTERVIEW"))
                .andExpect(jsonPath("$[1].changedOn").value(LocalDate.now(ZoneId.of("Europe/Stockholm")).toString()))
                .andExpect(jsonPath("$[2].status").value("APPLIED"))
                .andExpect(jsonPath("$[2].changedOn").value("2025-01-02"));
    }

    @Test
    void correctsInitialDateAndPreservesOriginalDateAndLaterHistory() throws Exception {
        String input = """
                {"title":"Test","employer":"Exempel","appliedOn":"2025-01-02"}
                """;
        String created = http.perform(post("/api/applications").contentType("application/json").content(input))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        Number id = JsonPath.read(created, "$.id");
        String url = "/api/applications/" + id;
        String update = """
                {"title":"Test","employer":"Exempel","appliedOn":"2025-01-03","status":"INTERVIEW"}
                """;
        http.perform(put(url).contentType("application/json").content(update)).andExpect(status().isOk());
        http.perform(put(url).contentType("application/json").content(update.replace("2025-01-03", "2025-01-04")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.appliedOn").value("2025-01-04"));
        http.perform(get(url + "/history"))
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].status").value("INTERVIEW"))
                .andExpect(jsonPath("$[0].changedOn").value(LocalDate.now(ZoneId.of("Europe/Stockholm")).toString()))
                .andExpect(jsonPath("$[1].changedOn").value("2025-01-04"))
                .andExpect(jsonPath("$[1].originalChangedOn").value("2025-01-02"));
    }

    @Test
    void rejectsUnsafeLinksWithoutSaving() throws Exception {
        http.perform(post("/api/applications").contentType("application/json").content("""
                {"title":"Testutvecklare","employer":"Exempel AB","appliedOn":"2025-01-02",
                 "advertisementUrl":"javascript:alert(1)"}
                """)).andExpect(status().isBadRequest());
        http.perform(get("/api/applications")).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void linksAnAdvertisementOnceAndKeepsTheLinkAfterRemovingTheSavedCopy() throws Exception {
        jdbc.sql("INSERT INTO saved_job_ad (jobsearch_id, is_it) VALUES ('test-ad', true)").update();
        String input = """
                {"title":"Testutvecklare","employer":"Exempel AB","appliedOn":"2025-01-02","jobSearchId":"test-ad"}
                """;
        String created = http.perform(post("/api/applications").contentType("application/json").content(input))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.jobSearchId").value("test-ad"))
                .andReturn().getResponse().getContentAsString();
        http.perform(post("/api/applications").contentType("application/json").content(input))
                .andExpect(status().isConflict());
        http.perform(delete("/api/saved-advertisements/test-ad")).andExpect(status().isNoContent());
        Number id = JsonPath.read(created, "$.id");
        String url = "/api/applications/" + id;
        http.perform(put(url).contentType("application/json").content("""
                {"title":"QA-utvecklare","employer":"Exempel AB","appliedOn":"2025-01-02","status":"INTERVIEW"}
                """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.jobSearchId").value("test-ad"));
        http.perform(get("/api/applications"))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].jobSearchId").value("test-ad"));
        http.perform(get(url + "/history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].status").value("INTERVIEW"))
                .andExpect(jsonPath("$[1].status").value("APPLIED"));
    }
}
