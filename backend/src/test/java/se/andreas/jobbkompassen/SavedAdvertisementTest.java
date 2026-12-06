package se.andreas.jobbkompassen;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=${TEST_DB_URL:jdbc:postgresql://localhost:5433/jobbkompassen_test}")
@AutoConfigureMockMvc
@Transactional
class SavedAdvertisementTest {
    @Autowired MockMvc http;
    @MockitoBean JobSearchClient jobSearch;

    @Test
    void savesOneSnapshotPerJobSearchIdAndKeepsApplicationsSeparate() throws Exception {
        var job = new JobSearchClient.JobAd("123", "Utvecklare", "Exempel AB", "2026-01-01T10:00:00",
                "2026-02-01T23:59:59", "Data/IT", true, "https://example.com/123");
        when(jobSearch.advertisement("123")).thenReturn(new JobSearchClient.FullAdvertisement(job, "Syntetisk annonstext.", null));

        http.perform(post("/api/applications").contentType(MediaType.APPLICATION_JSON).content("""
                {"title":"Redan sökt jobb","employer":"Exempel AB","appliedOn":"2025-01-02"}
                """)).andExpect(status().isCreated());

        http.perform(put("/api/saved-advertisements/123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.text").value("Syntetisk annonstext."));
        http.perform(put("/api/saved-advertisements/123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("123"));
        http.perform(get("/api/saved-advertisements"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].advertisementUrl").value("https://example.com/123"))
                .andExpect(jsonPath("$[0].applicationDeadline").value("2026-02-01T23:59:59"));
        verify(jobSearch, times(1)).advertisement("123");

        http.perform(delete("/api/saved-advertisements/123")).andExpect(status().isNoContent());
        http.perform(delete("/api/saved-advertisements/123")).andExpect(status().isNoContent());
        http.perform(get("/api/saved-advertisements")).andExpect(jsonPath("$.length()").value(0));
        http.perform(get("/api/applications"))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].title").value("Redan sökt jobb"));
    }
}
