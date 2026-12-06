package se.andreas.jobbkompassen;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.Locale;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
final class JobMailSync {
    static final ZoneId STOCKHOLM = ZoneId.of("Europe/Stockholm");
    private static final Logger LOG = LoggerFactory.getLogger(JobMailSync.class);
    private final OutlookJobMail outlook;
    private final JdbcClient jdbc;
    private final String strataUrl;
    private final AutomationSettings settings;
    private final TaskScheduler scheduler;
    private final WindowsAiPowerConfig power;
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile String result = "väntar på synk";
    private volatile Instant lastSuccess;
    private ScheduledFuture<?> nextSync;

    JobMailSync(OutlookJobMail outlook, JdbcClient jdbc, AutomationSettings settings, TaskScheduler scheduler,
                @Value("${JOB_MAIL_STRATA_URL:}") String strataUrl,
                @Value("${JOB_MAIL_WINDOWS_SSH:}") String ssh,
                @Value("${JOB_MAIL_WAKE_BROADCAST:}") String broadcast,
                @Value("${JOB_MAIL_WAKE_MAC:}") String mac) {
        this.outlook = outlook;
        this.jdbc = jdbc;
        this.strataUrl = strataUrl;
        this.settings = settings;
        this.scheduler = scheduler;
        this.power = new WindowsAiPowerConfig(ssh, broadcast, mac);
    }

    boolean configured() { return outlook.configured() && !strataUrl.isBlank(); }

    String result() { return result; }

    Instant lastSuccess() { return lastSuccess; }

    @EventListener(ApplicationReadyEvent.class)
    synchronized void configureSchedule() {
        var current = settings.mail();
        var trigger = current.enabled() ? new CronTrigger(current.cron(), STOCKHOLM) : null;
        cancelSchedule();
        if (trigger != null && configured()) nextSync = scheduler.schedule(this::sync, trigger);
    }

    @PreDestroy
    synchronized void cancelSchedule() {
        if (nextSync != null) {
            nextSync.cancel(false);
            nextSync = null;
        }
    }

    void sync() {
        if (configured() && outlook.connected() && reserve()) runSync();
    }

    boolean startManual(TaskScheduler scheduler) {
        if (!reserve()) return false;
        try {
            scheduler.schedule(this::runSync, Instant.now());
            return true;
        } catch (RuntimeException failed) {
            result = "kunde inte starta synken";
            running.set(false);
            throw failed;
        }
    }

    private boolean reserve() {
        if (!running.compareAndSet(false, true)) return false;
        result = "synkar";
        return true;
    }

    private void runSync() {
        try {
            syncFolder();
            lastSuccess = Instant.now();
            result = "synk klar";
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            result = "synken avbröts";
        } catch (RuntimeException | IOException failed) {
            result = "synken misslyckades och försöker igen vid nästa körning";
            // Provider errors can contain message content or credentials.
            LOG.warn("Jobbmejl kunde inte synkas ({})", failureType(failed));
        } finally {
            running.set(false);
        }
    }

    private void syncFolder() throws IOException, InterruptedException {
        String token = outlook.accessToken();
        String folder = findFolder(token, settings.mail().folder());
        String encoded = URLEncoder.encode(folder, StandardCharsets.UTF_8);
        String initial = "/me/mailFolders/" + encoded + "/messages/delta"
                + "?changeType=created&$select=id,subject,from,receivedDateTime&$top=25";
        String saved = outlook.read("delta");
        String path = saved.startsWith(folder + "\n") ? saved.substring(folder.length() + 1) : initial;
        String model = null;
        var windows = power.ssh().isBlank() ? null
                : new WindowsAiPower(power.ssh(), Path.of("/run/strata-ssh"), power.broadcast(), power.mac());
        var seen = new HashSet<String>();
        boolean retry = false;
        try (var strata = StrataJobRanker.connectForMail(strataUrl, windows)) {
            while (!path.isBlank()) {
                if (!seen.add(path)) throw new IOException("Microsoft upprepade samma sida");
                JsonNode page;
                try {
                    page = outlook.get(path, token);
                } catch (RestClientResponseException failed) {
                    if (failed.getStatusCode().value() != 410 || path.equals(initial)) throw failed;
                    path = initial;
                    continue;
                }
                if (page == null || !page.path("value").isArray()) throw new IOException("Ogiltig mejlsida");
                for (var item : page.path("value")) {
                    if (item.has("@removed")) continue;
                    String messageId = item.path("id").asText();
                    if (messageId.isBlank()) throw new IOException("Mejl saknar id");
                    if (processed(messageId)) continue;
                    String messagePath = "/me/mailFolders/" + encoded + "/messages/"
                            + URLEncoder.encode(messageId, StandardCharsets.UTF_8)
                            + "?$select=uniqueBody";
                    JsonNode message;
                    try {
                        message = outlook.get(messagePath, token);
                    } catch (RestClientResponseException failed) {
                        if (failed.getStatusCode().value() == 404) continue;
                        throw failed;
                    }
                    var uniqueBody = message.path("uniqueBody");
                    if (!"text".equalsIgnoreCase(uniqueBody.path("contentType").asText())
                            || !uniqueBody.path("content").isTextual()) {
                        retry = true;
                        continue;
                    }
                    String body = clip(uniqueBody.path("content").asText(), 12000);
                    String subject = clip(item.path("subject").asText(), 1000);
                    if (!body.isBlank() && model == null) model = strata.mailModel();
                    try {
                        var assessment = body.isBlank()
                                ? new StrataJobRanker.MailAssessment("", "Mejlet saknar brödtext att bedöma.")
                                : strata.assessMail(model, subject, body);
                        save(item, subject, body, assessment);
                    } catch (IOException | RestClientException failedAnalysis) {
                        retry = true;
                        LOG.warn("Strata kunde inte analysera ett jobbmejl ({})", failureType(failedAnalysis));
                    }
                }
                path = page.path("@odata.nextLink").asText();
                if (path.isBlank()) {
                    String delta = page.path("@odata.deltaLink").asText();
                    if (delta.isBlank()) throw new IOException("Microsoft saknar synkposition");
                    if (retry) throw new IOException("Minst ett mejl väntar på analys");
                    outlook.write("delta", folder + "\n" + delta);
                }
            }
        }
    }

    private static String failureType(Throwable failed) {
        if (failed instanceof RestClientResponseException http) return "HTTP " + http.getStatusCode().value();
        return NestedExceptionUtils.getMostSpecificCause(failed).getClass().getSimpleName();
    }

    private String findFolder(String token, String folderName) throws IOException {
        String path = "/me/mailFolders?$select=id,displayName";
        while (!path.isBlank()) {
            var page = outlook.get(path, token);
            for (var folder : page.path("value")) {
                if (folderName.equalsIgnoreCase(folder.path("displayName").asText())) {
                    String id = folder.path("id").asText();
                    if (!id.isBlank()) return id;
                }
            }
            path = page.path("@odata.nextLink").asText();
        }
        throw new IOException("Den valda Outlook-mappen hittades inte");
    }

    private boolean processed(String messageId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM job_mail_review WHERE message_id = :id)")
                .param("id", messageId).query(Boolean.class).single();
    }

    private void save(JsonNode item, String subject, String body, StrataJobRanker.MailAssessment assessment) {
        LocalDate date = Instant.parse(item.path("receivedDateTime").asText()).atZone(STOCKHOLM).toLocalDate();
        String sender = clip(item.path("from").path("emailAddress").path("address").asText(), 400);
        boolean rejection = !assessment.quote().isEmpty();
        Match match = rejection ? match(subject + "\n" + body, date)
                : new Match(null, "Ingen ansökan föreslogs eftersom mejlet inte bedömdes som ett avslag.");
        jdbc.sql("""
                INSERT INTO job_mail_review (message_id, received_on, sender, subject, evidence, application_id,
                    state, assessment, match_explanation)
                VALUES (:id, :date, :sender, :subject, :evidence, :application, :state, :assessment, :explanation)
                ON CONFLICT (message_id) DO NOTHING
                """).param("id", item.path("id").asText()).param("date", date)
                .param("sender", rejection ? sender : "").param("subject", subject)
                .param("evidence", assessment.quote()).param("application", match.applicationId(), Types.BIGINT)
                .param("assessment", assessment.summary()).param("explanation", match.explanation())
                .param("state", rejection ? "PENDING" : "IGNORED").update();
    }

    private Match match(String mail, LocalDate received) {
        String text = mail.toLowerCase(Locale.ROOT);
        var candidates = jdbc.sql("""
                SELECT id, title, employer, reference_number FROM job_application
                WHERE applied_on <= :date AND status <> 'REJECTED'
                """).param("date", received).query(Candidate.class).list();
        var references = candidates.stream().filter(app -> app.referenceNumber().length() >= 4
                && contains(text, app.referenceNumber())).toList();
        if (references.size() > 1) return new Match(null, "Referensnumret matchade flera ansökningar.");
        if (references.size() == 1) {
            var app = references.getFirst();
            return new Match(app.id(), "Referensnummer " + app.referenceNumber() + " i mejlet matchade bara "
                    + app.title() + " hos " + app.employer() + ".");
        }
        var titles = candidates.stream()
                .filter(app -> contains(text, app.employer()) && contains(text, app.title())).toList();
        if (titles.size() > 1) return new Match(null, "Arbetsgivare och tjänst i mejlet matchade flera ansökningar.");
        if (titles.isEmpty()) return new Match(null, "Inget sparat referensnummer eller par av arbetsgivare och tjänst matchade mejlet.");
        var app = titles.getFirst();
        return new Match(app.id(), "Både arbetsgivaren " + app.employer() + " och tjänsten "
                + app.title() + " stod i mejlet och matchade en enda ansökan.");
    }

    private static boolean contains(String text, String value) {
        if (value.isBlank()) return false;
        String expression = "(?<![\\p{L}\\p{N}])" + java.util.regex.Pattern.quote(value.toLowerCase(Locale.ROOT))
                + "(?![\\p{L}\\p{N}])";
        return java.util.regex.Pattern.compile(expression).matcher(text).find();
    }

    private static String clip(String value, int max) {
        if (value.length() <= max) return value;
        int end = Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max;
        return value.substring(0, end);
    }

    record Candidate(long id, String title, String employer, String referenceNumber) {}

    private record Match(Long applicationId, String explanation) {}

    private record WindowsAiPowerConfig(String ssh, String broadcast, String mac) {}
}
