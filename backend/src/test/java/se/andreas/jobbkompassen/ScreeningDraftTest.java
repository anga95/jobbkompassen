package se.andreas.jobbkompassen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

class ScreeningDraftTest {
    @Test
    void draftsFromTheCvAndOnlyOffersValidChoices() throws Exception {
        var login = mock(ChatGptLogin.class);
        var client = mock(ChatGptClient.class);
        var session = new MockHttpSession();
        when(login.access(session)).thenReturn("synthetic-token");
        var assistant = new ChatGptJobAssistant(login, client, new ObjectMapper());
        var output = """
                {"drafts":[
                  {"number":2,"answer":"","choices":["Java","Go"],"note":"","followUp":"","experienceIds":[8,999]},
                  {"number":3,"answer":"Jag skrev automatiserade tester.","choices":[],"note":"","followUp":"","experienceIds":[]},
                  {"number":4,"answer":"55 000 kr","choices":[],"note":"","followUp":"Vilket lönespann önskar du?","experienceIds":[]}
                ]}
                """;
        when(client.structured(eq("synthetic-token"), anyString(), any(), eq("screening_drafts"), anyMap()))
                .thenAnswer(call -> {
                    JsonNode payload = call.getArgument(2);
                    assertThat(payload.path("cv").asText()).contains("Syntetiskt CV");
                    assertThat(payload.path("answerOnly").toString()).isEqualTo("[2,3,4]");
                    assertThat(payload.toString()).contains("Automatiserade tester för ett REST-API i Java.",
                            "Ett projektexempel för den här rollen.");
                    return output;
                });

        var questions = List.of(
                new ScreeningForms.Question("Godkänn villkoren", "", List.of("Jag godkänner"), false, true, null),
                new ScreeningForms.Question("Välj teknik", "", List.of("Java", "SQL"), true, false, null),
                new ScreeningForms.Question("Vad gjorde du?", "", List.of(), false, false, 500),
                new ScreeningForms.Question("Vilken lön vill du ha?", "", List.of(), false, false, null));
        var material = new ChatGptJobAssistant.ScreeningMaterial("Syntetiskt CV med Java och automatiserade tester.", "",
                List.of(new ExperienceProfileStore.Fact("Vad gjorde du?", "Ett projektexempel för den här rollen.")),
                List.of(new ExperienceProfileStore.Experience(8, "API-utveckling", "Automatiserade tester för ett REST-API i Java.")));
        var drafts = assistant.draftScreening(session, "Utvecklare", "Utveckla i Java", questions, material);
        assertThat(drafts.get(0).choices()).isEmpty();
        assertThat(drafts.get(1).choices()).containsExactly("Java");
        assertThat(drafts.get(1).experienceSources()).containsExactly("API-utveckling");
        assertThat(drafts.get(2).answer()).isEqualTo("Jag skrev automatiserade tester.");
        assertThat(drafts.get(3).answer()).isEmpty();
        assertThat(drafts.get(3).followUp()).contains("lönespann");
    }
}
