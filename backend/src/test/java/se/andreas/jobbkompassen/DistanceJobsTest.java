package se.andreas.jobbkompassen;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=${TEST_DB_URL:jdbc:postgresql://localhost:5433/jobbkompassen_test}",
        "JOB_MAIL_CRON=-"
})
@AutoConfigureMockMvc
class DistanceJobsTest {
    @Autowired DistanceJobStore jobs;
    @Autowired ApplicationDocumentStore documents;
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired ExperienceProfileStore experiences;

    @Test
    void keepsSavedJobsAndOnlySendsMissingOrChangedAssessmentsToChatGpt() throws Exception {
        var good = new DistanceJobScanner.Source(2, 2, List.of());
        var failed = new DistanceJobScanner.Source(0, 0, List.of("Källan svarade inte"));
        var first = job("test-1", "Java och automatiserade tester");
        var second = job("test-2", "Java");
        var changed = job("test-2", "Java och Kubernetes");
        String syntheticCv = "CV för Exempelperson med Java.";
        byte[] pdf = pdfWithText(syntheticCv);
        assertThat(DistanceJobRefresh.readCv(new ApplicationDocumentStore.Content(pdf, null))).isEqualTo(syntheticCv);
        var cv = documents.insert(ApplicationDocumentStore.Kind.CV, "Syntetiskt distanstest", pdf, null);
        var otherCv = documents.insert(ApplicationDocumentStore.Kind.CV, "Andra test-CV:t", null, "Test");
        var scanner = mock(DistanceJobScanner.class);
        var counts = new AtomicInteger();
        var batchSizes = new CopyOnWriteArrayList<Integer>();
        var client = mock(ChatGptClient.class);
        var login = mock(ChatGptLogin.class);
        when(login.access(any())).thenReturn("synthetic-token");
        when(client.structured(anyString(), anyString(), any(), eq("distance_jobs"), anyMap())).thenAnswer(call -> {
            JsonNode payload = call.getArgument(2);
            assertThat(payload.path("cv").asText()).isEqualTo(syntheticCv);
            var advertisements = payload.path("listings");
            batchSizes.add(advertisements.size());
            if (advertisements.size() > 1) {
                throw new ChatGptClient.MatchFailure(ChatGptClient.Failure.REJECTED, 422, "test_group", "");
            }
            counts.addAndGet(advertisements.size());
            var content = json.createObjectNode();
            content.putArray("results").addObject().put("id", 1).put("score", 66)
                    .put("reason", "Relevant Javaerfarenhet.").put("gap", "");
            return content.toString();
        });
        var refresh = new DistanceJobRefresh(scanner, jobs, documents, new ChatGptJobAssistant(login, client, json),
                experiences, json);
        String original = jobs.preferences();
        try {
            when(scanner.scan()).thenReturn(new DistanceJobScanner.Scan(List.of(first, second), Map.of("Platsbanken", good)));
            run(refresh, cv.id());
            assertThat(refresh.progress().ranked()).isEqualTo(2);
            assertThat(refresh.progress().finishedAt()).isAfterOrEqualTo(refresh.progress().startedAt());
            assertThat(batchSizes).containsExactly(2, 1, 1);
            assertThat(counts).hasValue(2);

            http.perform(put("/api/distance-jobs/{id}/saved", first.id())
                    .contentType("application/json").content("{\"saved\":true}")).andExpect(status().isNoContent());
            run(refresh, cv.id());
            assertThat(jobs.pending(cv.id(), refresh.rankingContext().key())).isEmpty();
            assertThat(counts).hasValue(2);

            when(scanner.scan()).thenReturn(new DistanceJobScanner.Scan(List.of(changed), Map.of("Platsbanken", failed)));
            run(refresh, cv.id());
            assertThat(counts).hasValue(3);
            assertThat(refresh.progress().incompleteSources()).containsExactly("Platsbanken");
            assertThat(jobs.list(cv.id(), refresh.rankingContext().key())).allMatch(DistanceJobStore.ListedJob::active);
            assertThat(jobs.pending(otherCv.id(), refresh.rankingContext().key())).hasSize(2);

            when(scanner.scan()).thenReturn(new DistanceJobScanner.Scan(List.of(changed), Map.of("Platsbanken", good)));
            run(refresh, cv.id());
            assertThat(jobs.list(cv.id(), refresh.rankingContext().key())).anyMatch(job -> job.id().equals(first.id()) && job.saved() && !job.active()
                    && job.score() != null && job.ad().path("applicationUrl").asText().equals(first.applicationUrl()));
            http.perform(get("/api/distance-jobs").param("cvId", Long.toString(cv.id())))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.jobs.length()").value(2))
                    .andExpect(jsonPath("$.jobs[0].id").value(changed.id()))
                    .andExpect(jsonPath("$.jobs[1].saved").value(true))
                    .andExpect(jsonPath("$.jobs[0].provider").value("ChatGPT"))
                    .andExpect(jsonPath("$.jobs[1].ad.description").doesNotExist());
            http.perform(post("/api/distance-jobs/refresh").contentType("application/json")
                    .content(json.writeValueAsBytes(new DistanceJobsController.Refresh(cv.id()))))
                    .andExpect(status().isUnauthorized());
            http.perform(put("/api/distance-jobs/preferences").contentType("application/json")
                    .content(json.writeValueAsBytes(new DistanceJobsController.Preferences("Mer testautomation"))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.text").value("Mer testautomation"));
            assertThat(jobs.pending(cv.id(), refresh.rankingContext().key())).hasSize(1);
            assertThat(refresh.start(cv.id(), new MockHttpSession(), first.id())).isTrue();
            await().until(() -> !refresh.progress().running());
            assertThat(refresh.progress().ranked()).isEqualTo(1);
            assertThat(counts).hasValue(4);
            assertThat(jobs.list(cv.id(), refresh.rankingContext().key())).anyMatch(job -> job.id().equals(first.id()) && job.score() != null);
            assertThat(jobs.pending(cv.id(), refresh.rankingContext().key())).extracting(DistanceJobStore.Pending::id)
                    .containsExactly(changed.id());
            run(refresh, cv.id());
            assertThat(counts).hasValue(5);
            assertThat(jdbc.sql("SELECT count(*) FROM distance_job_chatgpt_assessment WHERE cv_id = :cv")
                    .param("cv", cv.id()).query(Integer.class).single()).isEqualTo(5);

            http.perform(put("/api/distance-jobs/{id}/saved", first.id())
                    .contentType("application/json").content("{\"saved\":false}")).andExpect(status().isNoContent());
            assertThat(jobs.list(cv.id(), refresh.rankingContext().key())).extracting(DistanceJobStore.ListedJob::id).containsExactly(changed.id());
        } finally {
            refresh.shutdown();
            jobs.savePreferences(original);
            jdbc.sql("DELETE FROM distance_job WHERE id IN (:ids)").param("ids", List.of(first.id(), second.id())).update();
            jdbc.sql("DELETE FROM application_document WHERE id IN (:ids)").param("ids", List.of(cv.id(), otherCv.id())).update();
        }
    }

    private static void run(DistanceJobRefresh refresh, long cvId) {
        assertThat(refresh.start(cvId, new MockHttpSession())).isTrue();
        await().until(() -> !refresh.progress().running());
    }

    private static DistanceJob job(String sourceId, String description) {
        return new DistanceJob("Testutvecklare", "Exempel AB", List.of("Visby", "Stockholm"), "Test och QA",
                "Hybrid", "Arbetsform Hybrid", "2026-01-01", "2026-01-30", "Platsbanken",
                "https://example.test/" + sourceId, "https://example.test/" + sourceId + "/apply",
                description, sourceId);
    }

    private static byte[] pdfWithText(String text) throws IOException {
        try (var pdf = new PDDocument(); var output = new ByteArrayOutputStream()) {
            var page = new PDPage();
            pdf.addPage(page);
            try (var content = new PDPageContentStream(pdf, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(50, 700);
                content.showText(text);
                content.endText();
            }
            pdf.save(output);
            return output.toByteArray();
        }
    }

}
