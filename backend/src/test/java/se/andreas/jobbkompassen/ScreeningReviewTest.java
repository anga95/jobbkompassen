package se.andreas.jobbkompassen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import se.andreas.jobbkompassen.ScreeningDraftStore.Edit;
import se.andreas.jobbkompassen.ScreeningDraftStore.JobKey;

@SpringBootTest(properties = "spring.datasource.url=${TEST_DB_URL:jdbc:postgresql://localhost:5433/jobbkompassen_test}")
@AutoConfigureMockMvc
@Transactional
class ScreeningReviewTest {
    private static final String BATCH = "/api/screening-batch";
    private static final String REVIEW = "/api/screening-review";
    private static final ScreeningForms.Question QUESTION =
            new ScreeningForms.Question("Beskriv erfarenheten", "", List.of(), false, false, 200);
    private static final ChatGptJobAssistant.ScreeningDraft GENERATED =
            new ChatGptJobAssistant.ScreeningDraft("Förslag från ChatGPT.", List.of(), "", "", List.of());
    @Autowired ObjectMapper json;
    @Autowired MockMvc http;
    @Autowired DistanceJobStore jobs;
    @Autowired ApplicationDocumentStore documents;
    @Autowired ScreeningDraftStore store;
    @Autowired JdbcClient jdbc;
    @MockitoBean ScreeningForms forms;
    @Autowired ScreeningReviewController screeningReview;
    @MockitoBean ChatGptJobAssistant assistant;

    @BeforeEach
    void prepareChatGpt() throws Exception {
        when(assistant.requireConnection(any())).thenReturn(new MockHttpSession());
        when(assistant.draftScreening(any(), any(), any(), anyList(), any())).thenReturn(List.of(GENERATED));
    }

    @Test
    void savesDraftEditsReviewsWithOptInCvAndRejectsAnOutdatedImport() throws Exception {
        var saved = saveJob("review");
        long cvId = cv();
        send(screening(saved), new ScreeningController.Draft(cvId, "Bara för testansökan", "", List.of()))
                .andExpect(status().isOk());
        var initial = store.find(saved).orElseThrow();
        http.perform(put(screening(saved) + "/workspace").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(
                        new ScreeningController.EditRequest(initial.revision(), 1, new Edit("Min egen redigering.", List.of(), "")))))
                .andExpect(status().isOk());

        send(screening(saved), new ScreeningController.Draft(cvId, "", "", List.of())).andExpect(status().isOk());
        var current = store.find(saved).orElseThrow();
        http.perform(get(screening(saved) + "/workspace")).andExpect(status().isOk())
                .andExpect(jsonPath("$.snapshot.edits.1.answer").value("Min egen redigering."));

        send(REVIEW + "/export", new ScreeningReviewController.ExportRequest(List.of(saved), false, true, false, false))
                .andExpect(status().isOk()).andExpect(jsonPath("$.jobs[0].cv").isEmpty())
                .andExpect(jsonPath("$.jobs[0].experienceProfile").isEmpty())
                .andExpect(jsonPath("$.jobs[0].questions[0].draft.answer").value(GENERATED.answer()));
        send(REVIEW + "/export", new ScreeningReviewController.ExportRequest(List.of(saved), false, false, true, false))
                .andExpect(status().isOk()).andExpect(jsonPath("$.jobs[0].advertisement").isEmpty())
                .andExpect(jsonPath("$.jobs[0].cv").value("Syntetiskt CV."));
        var review = new ScreeningReviewController.Review("jobbkompassen-review-v1", List.of(
                new ScreeningReviewController.Change(saved, current.revision(), 1, new Edit("Godkänt svar.", List.of(), "Saklig rättelse."))));
        send(REVIEW + "/preview", review).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].before.answer").value("Min egen redigering."))
                .andExpect(jsonPath("$[0].after.answer").value("Godkänt svar."));
        assertThat(store.find(saved).orElseThrow().snapshot().edits().get(1).answer()).isEqualTo("Min egen redigering.");
        var material = screeningReview.export(new ScreeningReviewController.ExportRequest(List.of(saved), false, false, false, false),
                new MockHttpServletRequest());
        when(assistant.respond(any(), eq(ChatGptJobAssistant.REVIEW), any(), any()))
                .thenReturn(json.valueToTree(review));
        var proposal = screeningReview.reviewWithChatGpt(new MockHttpSession(), material);
        assertThat(json.readValue(proposal, ScreeningReviewController.Review.class)).isEqualTo(review);
        assertThat(store.find(saved).orElseThrow().snapshot().edits().get(1).answer()).isEqualTo("Min egen redigering.");
        http.perform(get(screening(saved) + "/history")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].event").value("review"))
                .andExpect(jsonPath("$[0].payload.model").value(ChatGptLogin.MODEL))
                .andExpect(jsonPath("$[0].payload.changes[0].edit.answer").value("Godkänt svar."));
        send(REVIEW + "/apply", review).andExpect(status().isNoContent());
        http.perform(get(screening(saved) + "/history")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].event").value("approved"))
                .andExpect(jsonPath("$[1].event").value("review"))
                .andExpect(jsonPath("$[2].event").value("generated"));
        assertThat(store.find(saved).orElseThrow().snapshot().edits().get(1).answer()).isEqualTo("Godkänt svar.");
        send(REVIEW + "/apply", review).andExpect(status().isConflict());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void batchKeepsGoingWhenAJobFailsOrHasNoReadableFormAndReusesOneConnection() throws Exception {
        var first = saveJob("batch-failure");
        var second = saveJob("batch-no-questions");
        var third = saveJob("batch-readable");
        long cvId = cv();
        var keys = List.of(first, second, third);
        try {
            when(forms.fetch("https://example.org/batch-no-questions"))
                    .thenReturn(new ScreeningForms.Form(null, List.of(), "Inga läsbara frågor."));
            when(assistant.draftScreening(any(), eq("batch-failure"), any(), anyList(), any()))
                    .thenThrow(new IOException("Syntetiskt anropsfel"));
            org.mockito.Mockito.clearInvocations(assistant);

            send(BATCH, new ScreeningController.BatchRequest(cvId, keys)).andExpect(status().isAccepted());
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> http.perform(get(BATCH))
                    .andExpect(jsonPath("$.running").value(false))
                    .andExpect(jsonPath("$.completed[0].status").value("failed"))
                    .andExpect(jsonPath("$.completed[1].status").value("no_questions"))
                    .andExpect(jsonPath("$.completed[2].status").value("saved")));
            assertThat(store.find(third)).isPresent();
            verify(assistant).requireConnection(any());
        } finally {
            for (var key : keys) {
                jdbc.sql("DELETE FROM screening_draft WHERE ad_id = :id").param("id", key.id()).update();
                jdbc.sql("DELETE FROM distance_job WHERE id = :id").param("id", key.id()).update();
            }
            jdbc.sql("DELETE FROM application_document WHERE id = :id").param("id", cvId).update();
        }
    }

    private JobKey saveJob(String name) throws Exception {
        var ad = new DistanceJob(name, "Testarbetsgivare", List.of(), "Utveckling", "Hybrid", "",
                null, null, "Test", "https://example.org/" + name, null, "Syntetisk annons", name);
        jobs.importScan(new DistanceJobScanner.Scan(List.of(ad), Map.of()));
        jobs.setSaved(ad.id(), true);
        when(forms.fetch(ad.url())).thenReturn(new ScreeningForms.Form(ad.url(), List.of(QUESTION), null));
        return new JobKey("distance-jobs", ad.id());
    }

    private long cv() {
        return documents.insert(ApplicationDocumentStore.Kind.CV, "CV för urvalstest", null, "Syntetiskt CV.").id();
    }

    private static String screening(JobKey key) {
        return "/api/" + key.source() + "/" + key.id() + "/screening";
    }

    private ResultActions send(String path, Object body) throws Exception {
        return http.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)));
    }
}
