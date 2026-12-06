package se.andreas.jobbkompassen;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

final class TelegramSchedule implements Runnable {
    private final Supplier<Settings> settings;
    private final Path deliveries;
    private final Clock clock;
    private final Consumer<Settings> send;
    private boolean ready;
    private boolean unavailable;

    TelegramSchedule(Supplier<Settings> settings, Path deliveries, Clock clock, Consumer<Settings> send) {
        this.settings = settings;
        this.deliveries = deliveries;
        this.clock = clock;
        this.send = send;
    }

    static Supplier<Settings> source(String address) {
        URI endpoint;
        try {
            endpoint = URI.create(address);
        } catch (IllegalArgumentException invalid) {
            throw badAddress();
        }
        if (!"http".equals(endpoint.getScheme()) || !"127.0.0.1".equals(endpoint.getHost())
                || endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null
                || !"/api/automation-settings/telegram".equals(endpoint.getPath())) throw badAddress();
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER).proxy(HttpClient.Builder.NO_PROXY).build());
        factory.setReadTimeout(Duration.ofSeconds(3));
        var http = RestClient.builder().requestFactory(factory).build();
        return () -> http.get().uri(endpoint).retrieve().body(Settings.class);
    }

    private static TelegramWatch.WatchFailure badAddress() {
        return new TelegramWatch.WatchFailure("TELEGRAM_SETTINGS_URL måste peka på Jobbkompassens lokala inställnings-API.");
    }

    @Override
    public void run() {
        Settings current;
        try {
            current = settings.get();
            if (current == null || current.time() == null || current.preferences() == null) throw new IllegalStateException();
        } catch (RestClientException | IllegalStateException failed) {
            if (!unavailable) System.err.println("Telegram kunde inte läsa webbinställningarna. Försöker igen.");
            unavailable = true;
            return;
        }
        unavailable = false;
        if (!ready) {
            System.out.println("Telegram-bevakningen använder webbinställningar.");
            ready = true;
        }
        var now = ZonedDateTime.now(clock).withZoneSameInstant(GotlandJobDigest.STOCKHOLM);
        if (!current.enabled() || !current.time().equals(now.toLocalTime().truncatedTo(ChronoUnit.MINUTES))) return;
        // Claim the date before delivery, including across a container restart.
        try {
            Files.createDirectories(deliveries);
            Files.createFile(deliveries.resolve(now.toLocalDate().toString()));
        } catch (FileAlreadyExistsException sent) {
            return;
        } catch (IOException failed) {
            System.err.println("Telegram kunde inte registrera dagens körning.");
            return;
        }
        send.accept(current);
    }

    record Settings(boolean enabled, @JsonFormat(pattern = "HH:mm") LocalTime time, String preferences) {}
}
