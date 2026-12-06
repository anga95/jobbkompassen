package se.andreas.jobbkompassen;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.datasource.url=${TEST_DB_URL:jdbc:postgresql://localhost:5433/jobbkompassen_test}")
@AutoConfigureMockMvc
@Transactional
class ChatGptMatchingTest {
    @Autowired MockMvc http;
    @Autowired JdbcClient jdbc;
    @MockitoBean ChatGptLogin login;
    @MockitoBean ChatGptClient client;

    @Test
    void sendsTheSelectedDocumentAndKeepsTheResultInTheRequestingSession() throws Exception {
        long id = jdbc.sql("INSERT INTO application_document (kind, title, body) VALUES ('CV', 'Test', 'Syntetiskt CV') RETURNING id")
                .query(Long.class).single();
        var session = new MockHttpSession();
        when(login.connected(session)).thenReturn(true);
        when(login.access(session)).thenReturn("synthetic-access");
        when(client.match(eq("synthetic-access"), eq("instruktion"), eq("annons"),
                eq(List.of(new ChatGptClient.DocumentInput(id, null, "Syntetiskt CV"))), eq(List.of())))
                .thenReturn("{\"matches\":[]}");
        String input = """
                {"instructions":"instruktion","payload":"annons","documentIds":[%d],"lookupUrls":[]}
                """.formatted(id);
        http.perform(post("/api/chatgpt/matches").contentType("application/json").content(input))
                .andExpect(status().isUnauthorized());
        var response = http.perform(post("/api/chatgpt/matches").session(session).contentType("application/json").content(input))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String resultUrl = "/api/chatgpt/matches/" + JsonPath.read(response, "$.id");
        http.perform(get(resultUrl).session(new MockHttpSession())).andExpect(status().isNotFound());
        String result = "running";
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (result.equals("running") && System.nanoTime() < deadline) {
            result = JsonPath.read(http.perform(get(resultUrl).session(session)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString(), "$.status");
            if (result.equals("running")) Thread.sleep(10);
        }
        assertEquals("done", result);
        http.perform(get(resultUrl).session(session)).andExpect(jsonPath("$.text").value("{\"matches\":[]}"));
    }
}
