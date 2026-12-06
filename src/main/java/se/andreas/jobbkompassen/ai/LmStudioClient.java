package se.andreas.jobbkompassen.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

public class LmStudioClient {

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final URI endpoint;
    private final String model;

    public LmStudioClient(String baseUrl, String model) {
        this.endpoint = URI.create(baseUrl + "/api/v1/chat");
        this.model = model;
    }

    public String chat(String instructions, String input)
            throws IOException, InterruptedException {

        var body = Map.of(
                "model", model,
                "system_prompt", instructions,
                "input", input,
                "reasoning", "off",
                "temperature", 0.2,
                "max_output_tokens", 2400,
                "stream", true,
                "store", false
        );

        var request = HttpRequest.newBuilder()
                .uri(endpoint)
                .timeout(Duration.ofMinutes(5))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        mapper.writeValueAsString(body)
                ))
                .build();

        var response = httpClient.send(
                request,
                HttpResponse.BodyHandlers.ofLines()
        );

        JsonNode result = null;

        try (var lines = response.body()) {
            if (response.statusCode() != 200) {
                throw new IOException(
                        "LM Studio HTTP " + response.statusCode()
                                + ": " + String.join("\n", lines.toList())
                );
            }

            var iterator = lines.iterator();
            int receivedCharacters = 0;
            long lastUpdate = 0;
            while (iterator.hasNext()) {
                String line = iterator.next();

                // LM Studio sends events in the format "data: {json}"
                if (!line.startsWith("data:")) {
                    continue;
                }

                var event = mapper.readTree(line.substring(5).strip());
                String type = event.path("type").asText();

                switch (type) {
                    case "chat.start" ->
                            System.out.println("Anrop mottaget.");

                    case "model_load.start" ->
                            System.out.println("Laddar modellen...");

                    case "prompt_processing.progress" ->
                            System.out.printf(
                                    "Läser instruktion och annons: %.0f%%%n",
                                    event.path("progress").asDouble() * 100
                            );

                    case "message.start" ->
                            System.out.print("Genererar svar...");

                    case "message.delta" -> {
                        receivedCharacters += event.path("content").asText().length();

                        long now = System.nanoTime();
                        if (now - lastUpdate > 500_000_000L){
                            System.out.printf(
                                    "\rGenererar svar... %d tecken mottagna",
                                    receivedCharacters
                            );
                            System.out.flush();
                            lastUpdate = now;
                        }
                    }

                    case "message.end" ->
                            System.out.printf(
                                    "\rSvar klart: %d tecken mottagna.          %n",
                                    receivedCharacters
                            );

                    case "error" ->
                            throw new IOException(
                                    event.path("error").path("message")
                                            .asText("Okänt streamingfel")
                            );

                    case "chat.end" ->
                            result = event.path("result");

                    default -> {
                        // other events are ignored
                    }
                }

                if ("chat.end".equals(type)) {
                    break;
                }
            }
        }

        if (result == null || result.isMissingNode()) {
            throw new IOException("Anslutningen avslutades utan slutresultat.");
        }

        for (var item : result.path("output")) {
            if ("message".equals(item.path("type").asText())) {
                String content = item.path("content").asText();

                if (!content.isBlank()) {
                    return content;
                }
            }
        }
        throw new IOException("No message found in LM Studio response");
    }

    public String getModel() {
        return model;
    }
}
