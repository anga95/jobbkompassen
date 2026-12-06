package se.andreas.jobbkompassen;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChatGptClientTest {
    private final ChatGptClient client = new ChatGptClient(new ObjectMapper());

    @AfterEach
    void close() {
        client.close();
    }

    @Test
    void readsFinalTextAndIgnoresSearchEvents() throws Exception {
        assertEquals("syntetiskt svar", client.completed(stream("""
                data: {"type":"response.web_search_call.completed"}

                data: {"type":"response.completed","response":{"status":"completed",
                data: "output":[{"type":"message","content":[{"type":"output_text","text":"syntetiskt svar"}]}]}}

                """)));
    }

    @Test
    void readsTextDeltasWhenTheTerminalEventIsEmptyAndHasNoTrailingBlankLine() throws Exception {
        String events = """
                data: {"type":"response.output_text.delta","delta":"syntetiskt "}

                data: {"type":"response.output_text.delta","delta":"svar"}

                data: {"type":"response.completed","response":{"status":"completed","output":[]}}
                """.stripTrailing();
        assertEquals("syntetiskt svar", client.completed(stream(events)));
    }

    @Test
    void readsACompressedEventStreamEvenWithAGenericMediaType() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(bytes)) {
            gzip.write(("data: {\"type\":\"response.completed\",\"response\":" + responseObject("completed").replace("\n", "") + "}")
                    .getBytes(StandardCharsets.UTF_8));
        }
        assertEquals("syntetiskt svar",
                client.readResponse(new ByteArrayInputStream(bytes.toByteArray()), true, "application/octet-stream"));
    }

    @Test
    void onlyAcceptsJsonWithAnExplicitlyCompletedResponse() throws Exception {
        assertEquals("syntetiskt svar", readBody(responseObject("completed"), "application/json"));
        assertThrows(ChatGptClient.MatchFailure.class, () -> readBody(responseObject("incomplete"), "application/json"));
        var result = assertThrows(ChatGptClient.MatchFailure.class,
                () -> readBody("{\"detail\":\"privat innehåll\"}", "application/json"));
        assertEquals("HTTP 200 · response_gateway_detail", result.reference());
        result = assertThrows(ChatGptClient.MatchFailure.class,
                () -> readBody("<html>privat innehåll</html>", "text/html"));
        assertEquals("HTTP 200 · response_markup", result.reference());
    }

    @Test
    void doesNotTreatAPartialOrRateLimitedResponseAsAResult() {
        assertThrows(IOException.class, () -> client.completed(stream("""
                data: {"type":"response.output_text.delta","delta":"partial"}

                """)));
        var limited = assertThrows(ChatGptClient.MatchFailure.class, () -> client.completed(stream("""
                data: {"type":"response.failed","response":{"error":{"code":"subscription_sharing_usage_limit_exceeded"}}}

                """)));
        assertEquals(ChatGptClient.Failure.LIMIT, limited.category);
    }

    @Test
    void keepsOnlyRecognizedErrorDetailsForSupport() throws Exception {
        var json = new ObjectMapper();
        var unsupported = ChatGptClient.failure(400, json.readTree("""
                {"code":"subscription_sharing_unsupported_capability","param":"input[0].content[1].file_data",
                 "message":"private payload"}
                """));
        assertEquals(ChatGptClient.Failure.REJECTED, unsupported.category);
        assertEquals("HTTP 400 · subscription_sharing_unsupported_capability · input[0].content[1].file_data", unsupported.reference());
        var foreign = ChatGptClient.failure(403, json.readTree("""
                {"code":"private_data","param":"input.private","message":"private payload"}
                """));
        assertEquals(ChatGptClient.Failure.FORBIDDEN, foreign.category);
        assertEquals("HTTP 403", foreign.reference());
    }

    private static BufferedReader stream(String events) {
        return new BufferedReader(new StringReader(events));
    }

    private String readBody(String body, String mediaType) throws IOException {
        return client.readResponse(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)), false, mediaType);
    }

    private static String responseObject(String status) {
        return """
                {"object":"response","status":"%s","output":[
                  {"type":"message","content":[{"type":"output_text","text":"syntetiskt svar"}]}
                ]}
                """.formatted(status);
    }
}
