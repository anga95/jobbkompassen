package se.andreas.jobbkompassen;

import com.fasterxml.jackson.annotation.JsonAlias;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

record DistanceJob(
        String title, String employer, List<String> locations, String role, String mode, String evidence,
        String published, String deadline, String source, String url,
        @JsonAlias("application_url") String applicationUrl, String description,
        @JsonAlias("source_id") String sourceId) {

    DistanceJob {
        locations = locations.stream().distinct().sorted().toList();
        url = webLink(url);
        applicationUrl = webLink(applicationUrl);
        if (url == null || sourceId == null || sourceId.isBlank()) {
            throw new IllegalArgumentException("Annonsen saknar giltig länk eller id");
        }
    }

    String id() {
        return hash(source + "\n" + sourceId);
    }

    String fingerprint() {
        return hash(String.join("\n", title, employer, String.join(", ", locations), role, mode, evidence,
                description.replaceAll("\\s+", " ").strip()));
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String webLink(String url) {
        if (url == null || url.length() > 2048) return null;
        try {
            var uri = URI.create(url);
            if (uri.getHost() != null && uri.getUserInfo() == null
                    && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
                return url;
            }
        } catch (IllegalArgumentException invalid) {
            // Omit malformed links.
        }
        return null;
    }
}
