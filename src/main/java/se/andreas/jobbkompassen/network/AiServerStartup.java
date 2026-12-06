package se.andreas.jobbkompassen.network;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

public class AiServerStartup {

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    public void ensureReady(
            String BaseUrl,
            String macAddress,
            String broadcastAddress
    ) throws IOException, InterruptedException {
        URI endpoint = URI.create(BaseUrl.replaceAll("/+$", "") + "/api/v1/models");

        if (isReady(endpoint)) {
            System.out.println("LM Studio är tillgängligt.");
            return;
        }

        System.out.println("Skickar bäckningspaketet...");
        WakeOnLan.wake(macAddress, broadcastAddress);

        System.out.println("Väntar på LM Studio...");

        long deadline = System.nanoTime() + Duration.ofMinutes(2).toNanos();

        while (System.nanoTime() < deadline) {
            if (isReady(endpoint)) {
                System.out.println("LM Studio är tillgängligt!");
                return;
            }

            Thread.sleep(2_000);
        }

        throw new IOException(
                "LM Studio svarade inte inom cirka två minuter. "
                + "Kontrollera att datorn är vaken och servern är startad."
        );
    }

    private boolean isReady(URI endpoint)
        throws IOException, InterruptedException {

        var request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(2))
                .GET()
                .build();

        final HttpResponse<Void> response;

        try {
            response = client.send(
                    request,
                    HttpResponse.BodyHandlers.discarding()
            );
        } catch (IOException exception) {
            return false;
        }

        if (response.statusCode() == 401 || response.statusCode() == 403) {
            throw new IOException(
                    "LM Studio nås, men nekade åtkomst: HTPP: " + response.statusCode()
            );
        }

        return response.statusCode() == 200;
    }
}
