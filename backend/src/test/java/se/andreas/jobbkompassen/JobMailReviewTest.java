package se.andreas.jobbkompassen;

import com.jayway.jsonpath.JsonPath;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=${TEST_DB_URL:jdbc:postgresql://localhost:5433/jobbkompassen_test}",
        "JOB_MAIL_CLIENT_ID=synthetic-client",
        "JOB_MAIL_STRATA_URL=http://127.0.0.1:1",
        "JOB_MAIL_CRON=-"
})
@AutoConfigureMockMvc
@Transactional
class JobMailReviewTest {
    @Autowired MockMvc http;
    @Autowired JdbcClient jdbc;

    @Test
    void updatesHistoryOnceAndOnlyAfterConfirmation() throws Exception {
        String created = http.perform(post("/api/applications").contentType("application/json").content("""
                {"title":"Testutvecklare","employer":"Exempel AB","appliedOn":"2025-01-01"}
                """)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        Number id = JsonPath.read(created, "$.id");
        jdbc.sql("""
                INSERT INTO job_mail_review (message_id, received_on, sender, subject, evidence, application_id, state) VALUES
                ('test-mail', DATE '2025-01-03', 'hr@example.test', 'Besked',
                'Vi gick vidare med andra kandidater.', :id, 'PENDING')
                """).param("id", id.longValue()).update();

        http.perform(get("/api/job-mail")).andExpect(status().isOk())
                .andExpect(jsonPath("$.reviews[0].applicationId").value(id.intValue()));
        String history = "/api/applications/" + id + "/history";
        http.perform(get(history)).andExpect(jsonPath("$[0].status").value("APPLIED"));
        String decision = "{\"messageId\":\"test-mail\",\"applicationId\":" + id + "}";
        http.perform(post("/api/job-mail/review").contentType("application/json").content(decision))
                .andExpect(status().isNoContent());
        http.perform(post("/api/job-mail/review").contentType("application/json").content(decision))
                .andExpect(status().isConflict());
        http.perform(get(history)).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].status").value("REJECTED"))
                .andExpect(jsonPath("$[0].changedOn").value("2025-01-03"));
        http.perform(get("/api/job-mail/history")).andExpect(status().isOk())
                .andExpect(jsonPath("$.mails[0].state").value("CONFIRMED"))
                .andExpect(jsonPath("$.mails[0].assessment").doesNotExist());
    }

    @Test
    void syncsTheJobFolderWithoutChangingStatus() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            var data = """
                    {"data":[{"id":"test-model"}]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, data.length);
            try (var output = exchange.getResponseBody()) { output.write(data); }
        });
        var failOnce = new AtomicBoolean(true);
        server.createContext("/v1/chat/completions", exchange -> {
            var input = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (input.contains("andra kandidater") && failOnce.getAndSet(false)) {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
                return;
            }
            boolean rejected = input.contains("andra kandidater");
            var content = new ObjectMapper().createObjectNode()
                    .put("citat", rejected ? "Vi gick vidare med andra kandidater." : "")
                    .put("bedömning", rejected ? "Arbetsgivaren har valt andra sökande." : "Mejlet bekräftar mottagen ansökan.");
            var response = new ObjectMapper().createObjectNode();
            response.putArray("choices").addObject().put("finish_reason", "stop")
                    .putObject("message").put("content", content.toString());
            var data = response.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, data.length);
            try (var output = exchange.getResponseBody()) { output.write(data); }
        });
        server.start();
        try {
            http.perform(post("/api/applications").contentType("application/json").content("""
                    {"title":"Testutvecklare","employer":"Exempel AB","appliedOn":"2025-01-01"}
                    """)).andExpect(status().isCreated());
            var graph = mock(OutlookJobMail.class);
            var json = new ObjectMapper();
            when(graph.configured()).thenReturn(true);
            when(graph.connected()).thenReturn(true);
            when(graph.accessToken()).thenReturn("test-token");
            when(graph.read("delta")).thenReturn("");
            when(graph.get(eq("/me/mailFolders?$select=id,displayName"), anyString())).thenReturn(json.readTree("""
                    {"value":[{"id":"skip","displayName":"Other"},{"id":"folder","displayName":"Jobb"}]}
                    """));
            String folder = "/me/mailFolders/folder/messages/";
            when(graph.get(startsWith(folder + "delta?"), anyString())).thenReturn(json.readTree("""
                    {"@odata.deltaLink":"https://graph.microsoft.com/v1.0/test",
                     "value":[{"id":"a","receivedDateTime":"2025-01-03T14:00:00Z","subject":"Testutvecklare hos Exempel AB"},
                              {"id":"b","receivedDateTime":"2025-01-03T14:00:00Z","subject":"Din ansökan"}]}
                    """));
            when(graph.get(eq(folder + "a?$select=uniqueBody"), anyString())).thenReturn(json.readTree("""
                    {"uniqueBody":{"contentType":"text","content":"Vi gick vidare med andra kandidater."}}
                    """));
            when(graph.get(eq(folder + "b?$select=uniqueBody"), anyString())).thenReturn(json.readTree("""
                    {"uniqueBody":{"contentType":"text","content":"Vi har tagit emot din ansökan."}}
                    """));
            var sync = new JobMailSync(graph, jdbc, new AutomationSettings(jdbc, "-", "Jobb"), null,
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "", "", "");
            sync.sync();
            assertThat(sync.lastSuccess()).isNull();
            verify(graph, never()).write(eq("delta"), anyString());
            assertThat(jdbc.sql("SELECT state FROM job_mail_review WHERE message_id = 'b'")
                    .query(String.class).single()).isEqualTo("IGNORED");
            sync.sync();
            assertThat(sync.result()).isEqualTo("synk klar");
            verify(graph).write("delta", "folder\nhttps://graph.microsoft.com/v1.0/test");
            verify(graph, times(2)).get(eq(folder + "a?$select=uniqueBody"), anyString());
            verify(graph).get(eq(folder + "b?$select=uniqueBody"), anyString());
            http.perform(get("/api/job-mail")).andExpect(jsonPath("$.reviews.length()").value(1))
                    .andExpect(jsonPath("$.reviews[0].applicationId").isNumber())
                    .andExpect(jsonPath("$.reviews[0].assessment").value("Arbetsgivaren har valt andra sökande."))
                    .andExpect(jsonPath("$.reviews[0].matchExplanation").value(
                            "Både arbetsgivaren Exempel AB och tjänsten Testutvecklare stod i mejlet och matchade en enda ansökan."));
            http.perform(get("/api/job-mail/history")).andExpect(jsonPath("$.mails.length()").value(1))
                    .andExpect(jsonPath("$.mails[0].subject").value("Din ansökan"))
                    .andExpect(jsonPath("$.mails[0].assessment").value("Mejlet bekräftar mottagen ansökan."));
            http.perform(get("/api/applications")).andExpect(jsonPath("$[0].status").value("APPLIED"));
        } finally {
            server.stop(0);
        }
    }
}
