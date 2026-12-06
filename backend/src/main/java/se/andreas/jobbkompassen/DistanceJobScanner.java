package se.andreas.jobbkompassen;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class DistanceJobScanner {
    private static final Set<String> SOURCES = Set.of("Platsbanken", "JobAd Links", "Saab", "Svenska Spel", "Nordnet");
    private final ObjectMapper json;
    private final Path script;

    DistanceJobScanner(ObjectMapper json, @Value("${DISTANCE_JOBS_SCAN_SCRIPT:}") String script) {
        this.json = json;
        var defaultPath = Path.of("experiments/distansjobb/scan.py");
        this.script = script.isBlank()
                ? (Files.exists(defaultPath) ? defaultPath : Path.of("..").resolve(defaultPath))
                : Path.of(script);
    }

    Scan scan() throws IOException, InterruptedException {
        var output = Files.createTempFile("jobbkompassen-distance-", ".json");
        try {
            var process = new ProcessBuilder("python3", script.toString(), "--json-only")
                    .redirectOutput(output.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
            process.environment().put("PYTHONIOENCODING", "utf-8");
            var running = process.start();
            try {
                if (!running.waitFor(8, TimeUnit.MINUTES) || running.exitValue() != 0) {
                    throw new IOException("Annonshämtningen blev inte klar");
                }
            } finally {
                if (running.isAlive()) running.destroyForcibly();
            }
            if (Files.size(output) > 32 * 1024 * 1024) throw new IOException("Annonslistan är för stor");
            var scan = json.readValue(output.toFile(), Scan.class);
            if (!SOURCES.equals(scan.sources().keySet())
                    || scan.jobs().stream().anyMatch(job -> !SOURCES.contains(job.source()))) {
                throw new IOException("Ogiltiga annonskällor");
            }
            return scan;
        } finally {
            Files.deleteIfExists(output);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Scan(List<DistanceJob> jobs, Map<String, Source> sources) {}

    record Source(int read, int matched, List<String> warnings) {}
}
