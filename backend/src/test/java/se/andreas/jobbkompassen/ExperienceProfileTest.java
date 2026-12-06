package se.andreas.jobbkompassen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = "spring.datasource.url=${TEST_DB_URL:jdbc:postgresql://localhost:5433/jobbkompassen_test}")
@AutoConfigureMockMvc
@Transactional
class ExperienceProfileTest {
    private static final String API = "/api/experience-profile";
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired ExperienceProfileStore store;

    @Test
    void addsUpdatesAndDeletesUserConfirmedFacts() throws Exception {
        var original = new ExperienceProfileStore.Fact("Har du erfarenhet av REST-API?", "Jag byggde REST-API:er i ett testprojekt.");
        String created = http.perform(post(API).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(original)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.facts").value(original.facts()))
                .andReturn().getResponse().getContentAsString();
        long id = json.readTree(created).path("id").asLong();
        http.perform(get(API)).andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(id));

        var updated = new ExperienceProfileStore.Fact("REST-API och systemintegration", "Jag testade integrationen 2025.");
        http.perform(put(API + "/{id}", id).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(updated)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.facts").value(updated.facts()));

        http.perform(get(API).with(request -> {
            request.setRemoteAddr("192.0.2.1");
            return request;
        })).andExpect(status().isForbidden());
        http.perform(post(API).contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"Teknik\",\"facts\":\" \"}"))
                .andExpect(status().isBadRequest());

        http.perform(delete(API + "/{id}", id)).andExpect(status().isNoContent());
        assertThat(store.list()).noneMatch(entry -> entry.id() == id);
    }

    @Test
    void prioritizesRelevantOlderFactsWhenTheProfileExceedsThePromptBudget() {
        var saved = store.add(new ExperienceProfileStore.Fact("REST-API", "Jag byggde systemintegrationer i ett testprojekt."));
        for (int i = 0; i < 8; i++) {
            store.add(new ExperienceProfileStore.Fact("Grafisk formgivning", "Formgivning ".repeat(150) + i));
        }

        var questions = List.of(new ScreeningForms.Question("Beskriv ditt arbete med REST-baserade systemintegrationer.",
                "", List.of(), false, false, null));
        assertThat(store.forQuestions(questions)).startsWith(saved).hasSizeLessThan(store.list().size());
    }
}
