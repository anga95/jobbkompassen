package se.andreas.jobbkompassen;

import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.http.HttpSession;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
class ChatGptLogin {
    static final String ISSUER = "https://auth.openai.com";
    static final String RESOURCE = "https://api.openai.com/v1";
    static final String MODEL = "gpt-6.1-sol";
    private static final String PLAN = "chatgpt.tokens.use.direct";
    private static final String SESSION = ChatGptLogin.class.getName();
    private static final SecureRandom RANDOM = new SecureRandom();
    private final ConcurrentHashMap<String, Pending> pending = new ConcurrentHashMap<>();
    private final ChatGptClient client;
    private final URI redirect;
    private final Path file;

    ChatGptLogin(ChatGptClient client,
                 @Value("${jobbkompassen.chatgpt.callback:http://127.0.0.1:8080/auth/callback}") URI redirect,
                 @Value("${jobbkompassen.chatgpt.registration:${user.home}/.jobbkompassen/chatgpt-registration.properties}") Path file) {
        if (!"http".equals(redirect.getScheme()) || !"127.0.0.1".equals(redirect.getHost()) || redirect.getPort() < 1
                || !"/auth/callback".equals(redirect.getRawPath()) || redirect.getRawQuery() != null
                || redirect.getFragment() != null || redirect.getUserInfo() != null) {
            throw new IllegalArgumentException("ChatGPT-callback ska vara en IPv4-loopbackadress");
        }
        this.client = client;
        this.redirect = redirect;
        this.file = file;
    }

    synchronized String start(HttpSession session) throws Exception {
        pending.entrySet().removeIf(item -> item.getValue().expired() || item.getValue().session() == session);
        if (pending.size() >= 20) throw new IllegalStateException();
        var info = registration();
        var discovery = client.get(URI.create(ISSUER + "/.well-known/openid-configuration"), null);
        if (!ISSUER.equals(discovery.path("issuer").asText())) throw new IllegalStateException();
        var authorize = endpoint(discovery, "authorization_endpoint");
        var endpoints = new Endpoints(endpoint(discovery, "token_endpoint"), endpoint(discovery, "jwks_uri"),
                endpoint(discovery, "revocation_endpoint"));
        var state = random();
        var attempt = new Pending(session, info, random(), random(), endpoints, Instant.now().plusSeconds(300));
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(attempt.verifier().getBytes(StandardCharsets.US_ASCII)));
        var fields = new java.util.LinkedHashMap<>(Map.of(
                "response_type", "code", "redirect_uri", redirect.toString(), "resource", RESOURCE,
                "scope", "openid profile email offline_access resource.invoke " + PLAN,
                "ext_agent_host_id", info.hostId(), "state", state, "nonce", attempt.nonce(),
                "code_challenge_method", "S256", "code_challenge", challenge));
        fields.put("client_id", info.clientId() == null ? "dynamic_agent_client" : info.clientId());
        if (info.clientId() == null) fields.put("agent_name_hint", "Jobbkompassen");
        pending.put(state, attempt);
        return authorize + "?" + form(fields);
    }

    boolean complete(String state, String code, String issuedId) throws Exception {
        var attempt = state == null ? null : pending.remove(state);
        if (attempt == null || attempt.expired() || code == null || code.isBlank()) return false;
        var info = attempt.registration();
        String clientId = info.clientId() == null ? issuedId : info.clientId();
        if (clientId == null || !clientId.matches("[A-Za-z0-9_-]{1,160}") ||
                (issuedId != null && !clientId.equals(issuedId))) return false;
        var endpoints = attempt.endpoints();
        var reply = client.postForm(endpoints.token(), Map.of(
                "grant_type", "authorization_code", "client_id", clientId, "code", code,
                "code_verifier", attempt.verifier(), "redirect_uri", redirect.toString(), "resource", RESOURCE));
        boolean accepted = false;
        try {
            String subject = verifyIdentity(required(reply, "id_token"), client.get(endpoints.jwks(), null),
                    clientId, attempt.nonce(), info.subject());
            var tokens = tokens(reply, endpoints, clientId, null);
            var models = client.get(URI.create(RESOURCE + "/models"), tokens.access()).path("models");
            if (!models.isArray() || java.util.stream.StreamSupport.stream(models.spliterator(), false)
                    .noneMatch(model -> MODEL.equals(model.path("slug").asText()))) return false;
            remember(info, clientId, subject);
            attempt.session().setAttribute(SESSION, tokens);
            accepted = true;
            return true;
        } finally {
            if (!accepted) revoke(endpoints, clientId, reply.path("refresh_token").asText(""));
        }
    }

    boolean connected(HttpSession session) {
        return current(session) != null;
    }

    synchronized String access(HttpSession session) throws Exception {
        var saved = current(session);
        if (saved == null) return null;
        if (saved.expires().isAfter(Instant.now().plusSeconds(30))) return saved.access();
        try {
            var reply = client.postForm(saved.endpoints().token(), Map.of(
                    "grant_type", "refresh_token", "client_id", saved.clientId(),
                    "refresh_token", saved.refresh(), "resource", RESOURCE));
            var refreshed = tokens(reply, saved.endpoints(), saved.clientId(), saved);
            session.setAttribute(SESSION, refreshed);
            return refreshed.access();
        } catch (Exception failed) {
            session.removeAttribute(SESSION);
            throw failed;
        }
    }

    synchronized void disconnect(HttpSession session) {
        var saved = current(session);
        if (session == null) return;
        pending.entrySet().removeIf(item -> item.getValue().session() == session);
        session.removeAttribute(SESSION);
        if (saved != null) revoke(saved.endpoints(), saved.clientId(), saved.refresh());
    }

    private void revoke(Endpoints endpoints, String clientId, String refresh) {
        if (refresh.isBlank()) return;
        try {
            client.postForm(endpoints.revoke(), Map.of("client_id", clientId, "token", refresh,
                    "token_type_hint", "refresh_token"));
        } catch (Exception ignored) {
            // The local session is already cleared. Never log a token response.
        }
    }

    private static Tokens current(HttpSession session) {
        return session == null ? null : (Tokens) session.getAttribute(SESSION);
    }

    private static Tokens tokens(JsonNode reply, Endpoints endpoints, String id, Tokens previous) {
        String scope = reply.path("scope").asText("");
        if ((!scope.isBlank() || previous == null) &&
                !java.util.List.of(scope.split("\\s+")).contains(PLAN)) throw new IllegalStateException();
        if (!"Bearer".equalsIgnoreCase(required(reply, "token_type"))) throw new IllegalStateException();
        String refresh = previous == null ? required(reply, "refresh_token")
                : reply.path("refresh_token").asText(previous.refresh());
        long ttl = reply.path("expires_in").asLong();
        if (ttl <= 0 || ttl > 86400 || refresh.isBlank()) throw new IllegalStateException();
        return new Tokens(required(reply, "access_token"), refresh, Instant.now().plusSeconds(ttl), endpoints, id);
    }

    private static String verifyIdentity(String raw, JsonNode jwks, String client, String nonce, String subject) throws Exception {
        var jwt = SignedJWT.parse(raw);
        var key = JWKSet.parse(jwks.toString()).getKeyByKeyId(jwt.getHeader().getKeyID());
        var algorithm = jwt.getHeader().getAlgorithm();
        boolean verified = (algorithm.equals(JWSAlgorithm.RS256) && key instanceof RSAKey rsa && jwt.verify(new RSASSAVerifier(rsa)))
                || (algorithm.equals(JWSAlgorithm.ES256) && key instanceof ECKey ec && jwt.verify(new ECDSAVerifier(ec)));
        var claims = jwt.getJWTClaimsSet();
        var expires = claims.getExpirationTime();
        if (!verified || !ISSUER.equals(claims.getIssuer()) || !claims.getAudience().contains(client)
                || (claims.getAudience().size() > 1 && !client.equals(claims.getStringClaim("azp")))
                || expires == null || !expires.toInstant().isAfter(Instant.now())
                || !nonce.equals(claims.getStringClaim("nonce")) || claims.getSubject() == null
                || claims.getSubject().isBlank() || (subject != null && !subject.equals(claims.getSubject()))) {
            throw new IllegalStateException();
        }
        return claims.getSubject();
    }

    private synchronized Registration registration() throws Exception {
        var properties = new Properties();
        if (Files.exists(file)) {
            try (var input = Files.newInputStream(file)) { properties.load(input); }
            return new Registration(properties.getProperty("hostId"), properties.getProperty("clientId"), properties.getProperty("subject"));
        }
        var info = new Registration("urn:uuid:" + UUID.randomUUID(), null, null);
        save(info);
        return info;
    }

    private synchronized void remember(Registration attempt, String clientId, String subject) throws Exception {
        var existing = registration();
        if (existing.clientId() != null && (!clientId.equals(existing.clientId()) || !subject.equals(existing.subject()))) {
            throw new IllegalStateException();
        }
        save(new Registration(attempt.hostId(), clientId, subject));
    }

    private void save(Registration info) throws Exception {
        var properties = new Properties();
        properties.setProperty("hostId", info.hostId());
        if (info.clientId() != null) {
            properties.setProperty("clientId", info.clientId());
            properties.setProperty("subject", info.subject());
        }
        var directory = file.toAbsolutePath().getParent();
        Files.createDirectories(directory);
        var temp = Files.createTempFile(directory, "chatgpt-", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            try (var output = Files.newOutputStream(temp)) { properties.store(output, "Jobbkompassen"); }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
    }

    private static URI endpoint(JsonNode discovery, String key) {
        var uri = URI.create(required(discovery, key));
        if (!"https".equals(uri.getScheme()) || !"auth.openai.com".equals(uri.getHost())
                || uri.getUserInfo() != null || uri.getFragment() != null || uri.getPort() != -1
                || uri.getRawQuery() != null) throw new IllegalStateException();
        return uri;
    }

    private static String required(JsonNode node, String key) {
        String value = node.path(key).asText("");
        if (value.isBlank()) throw new IllegalStateException();
        return value;
    }

    static String form(Map<String, String> values) {
        return values.entrySet().stream().map(entry -> URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8)
                + "=" + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8)).collect(Collectors.joining("&"));
    }

    private static String random() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(RANDOM.generateSeed(32));
    }

    private record Registration(String hostId, String clientId, String subject) {}
    private record Endpoints(URI token, URI jwks, URI revoke) {}
    private record Tokens(String access, String refresh, Instant expires, Endpoints endpoints, String clientId) {}
    private record Pending(HttpSession session, Registration registration, String verifier, String nonce,
                           Endpoints endpoints, Instant expires) {
        boolean expired() { return Instant.now().isAfter(expires); }
    }
}
