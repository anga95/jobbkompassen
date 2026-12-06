package se.andreas.jobbkompassen;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

@Component
final class OutlookJobMail {
    static final String GRAPH = "https://graph.microsoft.com/v1.0";
    private static final String SCOPES = "https://graph.microsoft.com/Mail.Read offline_access";
    private final RestClient graph = client(GRAPH, 25);
    private final RestClient microsoft = client("https://login.microsoftonline.com/consumers/oauth2/v2.0", 15);
    private final String clientId;
    private final Path directory;
    private String deviceCode;
    private Instant expires = Instant.EPOCH;
    private Instant nextPoll = Instant.EPOCH;
    private long pollSeconds;

    OutlookJobMail(@Value("${JOB_MAIL_CLIENT_ID:}") String clientId,
                   @Value("${JOB_MAIL_STATE_DIR:${user.home}/.jobbkompassen-mail}") String directory) {
        this.clientId = clientId;
        this.directory = Path.of(directory);
    }

    static RestClient client(String baseUrl, int seconds) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(seconds));
        return RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    boolean configured() { return !clientId.isBlank(); }

    synchronized boolean connected() { return Files.isRegularFile(directory.resolve("refresh-token")); }

    synchronized Login start() {
        var result = post("/devicecode", Map.of("scope", SCOPES));
        var verificationUri = URI.create(required(result, "verification_uri"));
        if (!"https".equals(verificationUri.getScheme()) || verificationUri.getUserInfo() != null
                || verificationUri.getPort() != -1 || !("www.microsoft.com".equalsIgnoreCase(verificationUri.getHost())
                || "microsoft.com".equalsIgnoreCase(verificationUri.getHost()))) {
            throw new IllegalArgumentException("Ogiltig verifieringsadress från Microsoft");
        }
        deviceCode = required(result, "device_code");
        pollSeconds = Math.max(5, result.path("interval").asLong(5));
        expires = Instant.now().plusSeconds(result.path("expires_in").asLong(900));
        nextPoll = Instant.now().plusSeconds(pollSeconds);
        return new Login(required(result, "user_code"), verificationUri.toString(), pollSeconds);
    }

    synchronized String finish() throws IOException {
        var now = Instant.now();
        if (deviceCode == null || !now.isBefore(expires)) return "expired";
        if (now.isBefore(nextPoll)) return "pending";
        nextPoll = now.plusSeconds(pollSeconds);
        try {
            var result = post("/token", Map.of("grant_type", "urn:ietf:params:oauth:grant-type:device_code",
                    "device_code", deviceCode));
            write("refresh-token", required(result, "refresh_token"));
            deviceCode = null;
            return "connected";
        } catch (RestClientResponseException failed) {
            var body = failed.getResponseBodyAs(JsonNode.class);
            return switch (body == null ? "" : body.path("error").asText()) {
                case "authorization_pending" -> "pending";
                case "slow_down" -> {
                    pollSeconds += 5;
                    nextPoll = now.plusSeconds(pollSeconds);
                    yield "pending";
                }
                case "authorization_declined", "expired_token", "bad_verification_code" -> "expired";
                default -> throw failed;
            };
        }
    }

    synchronized String accessToken() throws IOException {
        try {
            var result = post("/token", Map.of("grant_type", "refresh_token", "scope", SCOPES,
                    "refresh_token", read("refresh-token")));
            if (result.hasNonNull("refresh_token")) write("refresh-token", required(result, "refresh_token"));
            return required(result, "access_token");
        } catch (RestClientResponseException failed) {
            var body = failed.getResponseBodyAs(JsonNode.class);
            if (body != null && "invalid_grant".equals(body.path("error").asText())) {
                Files.deleteIfExists(directory.resolve("refresh-token"));
            }
            throw failed;
        }
    }

    JsonNode get(String path, String token) {
        URI uri = URI.create(path.startsWith("/") ? GRAPH + path : path);
        if (!"https".equals(uri.getScheme()) || !"graph.microsoft.com".equals(uri.getHost())
                || uri.getPort() != -1 || uri.getUserInfo() != null || !uri.getPath().startsWith("/v1.0/")) {
            throw new IllegalArgumentException("Ogiltig Graph-länk");
        }
        return graph.get().uri(uri).headers(headers -> {
            headers.setBearerAuth(token);
            headers.add("Prefer", "IdType=\"ImmutableId\", outlook.body-content-type=\"text\"");
        }).retrieve().body(JsonNode.class);
    }

    private JsonNode post(String path, Map<String, String> data) {
        var form = new LinkedMultiValueMap<String, String>();
        data.forEach(form::add);
        form.add("client_id", clientId);
        return microsoft.post().uri(path).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form).retrieve().body(JsonNode.class);
    }

    String read(String name) throws IOException {
        var file = directory.resolve(name);
        return Files.exists(file) ? Files.readString(file) : "";
    }

    void write(String name, String value) throws IOException {
        Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        var temporary = Files.createTempFile(directory, "mail-", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            Files.writeString(temporary, value);
            Files.move(temporary, directory.resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static String required(JsonNode node, String key) {
        String value = node.path(key).asText();
        if (value.isBlank()) throw new IllegalArgumentException("Microsofts svar saknar " + key);
        return value;
    }

    record Login(String code, String verificationUri, long pollSeconds) {}
}
