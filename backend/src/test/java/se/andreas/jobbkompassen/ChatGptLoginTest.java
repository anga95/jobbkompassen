package se.andreas.jobbkompassen;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Date;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.util.UriComponentsBuilder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ChatGptLoginTest {
    @TempDir Path directory;
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void acceptsOnlyTheSignedSessionAndConsumesStateOnce() throws Exception {
        var openAi = mock(ChatGptClient.class);
        URI issuer = URI.create(ChatGptLogin.ISSUER);
        URI token = issuer.resolve("/token");
        URI revoke = issuer.resolve("/revoke");
        URI jwks = issuer.resolve("/keys");
        when(openAi.get(eq(issuer.resolve("/.well-known/openid-configuration")), isNull()))
                .thenReturn(json.createObjectNode().put("issuer", issuer.toString())
                        .put("authorization_endpoint", issuer.resolve("/authorize").toString())
                        .put("token_endpoint", token.toString()).put("jwks_uri", jwks.toString())
                        .put("revocation_endpoint", revoke.toString()));
        var key = new RSAKeyGenerator(2048).keyID("test-key").generate();
        when(openAi.get(eq(jwks), isNull())).thenReturn(json.readTree(new JWKSet(key.toPublicJWK()).toString()));
        when(openAi.get(eq(URI.create(ChatGptLogin.RESOURCE + "/models")), eq("synthetic-access")))
                .thenReturn(json.readTree("{\"models\":[{\"slug\":\"gpt-6.1-sol\"}]}"));
        var login = new ChatGptLogin(openAi, URI.create("http://127.0.0.1:8080/auth/callback"), directory.resolve("registration"));
        var session = new MockHttpSession();
        var attempt = UriComponentsBuilder.fromUriString(login.start(session)).build().getQueryParams();
        assertEquals("dynamic_agent_client", attempt.getFirst("client_id"));
        assertEquals("S256", attempt.getFirst("code_challenge_method"));
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
                new JWTClaimsSet.Builder().issuer(issuer.toString()).audience("test-client").subject("test-account")
                        .expirationTime(Date.from(Instant.now().plusSeconds(300))).claim("nonce", attempt.getFirst("nonce")).build());
        jwt.sign(new RSASSASigner(key));
        when(openAi.postForm(eq(token), anyMap())).thenReturn(json.createObjectNode().put("id_token", jwt.serialize())
                .put("scope", "openid resource.invoke chatgpt.tokens.use.direct").put("token_type", "Bearer")
                .put("access_token", "synthetic-access").put("refresh_token", "synthetic-refresh").put("expires_in", 900));
        assertFalse(login.complete("wrong-state", "code", "test-client"));
        assertTrue(login.complete(attempt.getFirst("state"), "code", "test-client"));
        assertFalse(login.complete(attempt.getFirst("state"), "code", "test-client"));
        assertEquals("synthetic-access", login.access(session));
        assertFalse(login.connected(new MockHttpSession()));
        login.disconnect(session);
        assertFalse(login.connected(session));
        verify(openAi).postForm(eq(revoke), argThat(form -> "synthetic-refresh".equals(form.get("token"))));
        var saved = java.nio.file.Files.readString(directory.resolve("registration"));
        assertTrue(saved.contains("test-client"));
        assertFalse(saved.contains("synthetic-access") || saved.contains("synthetic-refresh"));
    }
}
