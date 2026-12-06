package se.andreas.jobbkompassen;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import jakarta.annotation.PreDestroy;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
class DistanceJobRefresh {
    private static final Logger LOG = LoggerFactory.getLogger(DistanceJobRefresh.class);
    private static final int BATCH_SIZE = 8;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final DistanceJobScanner scanner;
    private final DistanceJobStore jobs;
    private final ApplicationDocumentStore documents;
    private final ChatGptJobAssistant assistant;
    private final ExperienceProfileStore experiences;
    private final ObjectMapper json;
    private volatile Progress progress = new Progress(false, "", 0, 0, List.of(), null, null, null);

    DistanceJobRefresh(DistanceJobScanner scanner, DistanceJobStore jobs, ApplicationDocumentStore documents,
                       ChatGptJobAssistant assistant, ExperienceProfileStore experiences, ObjectMapper json) {
        this.scanner = scanner;
        this.jobs = jobs;
        this.documents = documents;
        this.assistant = assistant;
        this.experiences = experiences;
        this.json = json;
    }

    Progress progress() { return progress; }

    RankingContext rankingContext() {
        var preferences = jobs.preferences();
        var facts = experiences.forQuestions(List.of());
        var key = ChatGptJobAssistant.digest(json.valueToTree(
                List.of(ChatGptLogin.MODEL, ChatGptJobAssistant.RANKING.version(), preferences, facts)).toString());
        return new RankingContext(key, preferences, facts);
    }

    synchronized boolean start(Long cvId, HttpSession session) {
        return start(cvId, session, null);
    }

    synchronized boolean start(Long cvId, HttpSession session, String savedId) {
        if (progress.running()) return false;
        progress = new Progress(true, savedId == null ? "Hämtar annonser…" : "Förbereder bedömning…",
                0, 0, List.of(), progress.updatedAt(), Instant.now(), null);
        worker.execute(() -> refresh(cvId, session, savedId));
        return true;
    }

    private void refresh(Long cvId, HttpSession session, String savedId) {
        try {
            if (savedId != null) {
                assess(cvId, session, rankingContext(), savedId);
                return;
            }
            var scan = scanner.scan();
            jobs.importScan(scan);
            var warnings = scan.sources().entrySet().stream()
                    .filter(entry -> !entry.getValue().warnings().isEmpty()).map(java.util.Map.Entry::getKey)
                    .sorted().toList();
            progress = new Progress(true, "Annonser hämtade.", 0, 0, warnings,
                    warnings.size() < scan.sources().size() ? Instant.now() : progress.updatedAt(), progress.startedAt(), null);
            if (warnings.size() == scan.sources().size() && scan.jobs().isEmpty()) {
                finish("Ingen annonskälla kunde uppdateras. Tidigare annonser finns kvar.");
            } else if (cvId == null) {
                finish("Annonser uppdaterade.");
            } else {
                assess(cvId, session, rankingContext(), null);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            finish("Uppdateringen avbröts.");
        } catch (IOException | RuntimeException failed) {
            LOG.warn("Uppdatering av distansjobb misslyckades ({})", failed.getClass().getSimpleName());
            finish("Uppdateringen kunde inte slutföras. Försök igen.");
        }
    }

    private void assess(long cvId, HttpSession session, RankingContext context, String savedId) throws InterruptedException {
        var pending = jobs.pending(cvId, context.key(), savedId);
        if (pending.isEmpty()) {
            finish(savedId == null ? "Annonser uppdaterade. Alla aktuella annonser har redan en aktuell ChatGPT-bedömning för valt CV."
                    : "Annonsen har redan bedömts med det här underlaget eller har tagits bort från sparlistan.");
            return;
        }
        String updated = savedId == null ? "Annonser uppdaterade. " : "";
        String cv;
        try {
            cv = readCv(documents.findContent(cvId).orElseThrow());
        } catch (IOException | RuntimeException unreadable) {
            finish(updated + "CV:t kunde inte läsas.");
            return;
        }
        if (cv.isBlank()) {
            finish(updated + "CV:t saknar läsbar text. Välj ett CV i textformat eller en sökbar PDF.");
            return;
        }
        int done = 0;
        progress = new Progress(true, "Väntar på ChatGPT…", done, pending.size(),
                progress.incompleteSources(), progress.updatedAt(), progress.startedAt(), null);
        try {
            int index = 0;
            int batchSize = BATCH_SIZE;
            while (index < pending.size()) {
                int end = Math.min(index + batchSize, pending.size());
                var batch = pending.subList(index, end);
                try {
                    var assessments = assistant.assessDistanceJobs(session, cv, batch.stream().map(DistanceJobStore.Pending::ad).toList(),
                            context.preferences(), context.facts());
                    jobs.assess(batch, cvId, context.key(), assessments);
                    done += batch.size();
                } catch (ChatGptJobAssistant.InvalidReply invalid) {
                    LOG.warn("{} ({} annonser)", invalid.getMessage(), batch.size());
                    if (batch.size() > 1) {
                        batchSize = batch.size() / 2;
                        continue;
                    }
                }
                index = end;
                progress = new Progress(true, "Rangordnar annonser…", done, pending.size(),
                        progress.incompleteSources(), progress.updatedAt(), progress.startedAt(), null);
            }
            finish(done == pending.size() ? updated + (savedId == null ? "Nya bedömningar sparade." : "ChatGPT:s bedömning sparades.")
                    : updated + (savedId == null ? "Några annonser fick inget giltigt svar. Försök igen."
                            : "Annonsen fick ingen giltig bedömning. Försök igen."));
        } catch (IOException failed) {
            LOG.warn("ChatGPT kunde inte bedöma distansjobb ({})", failed.getClass().getSimpleName());
            finish(ChatGptJobAssistant.failureMessage(failed,
                    updated + "ChatGPT kunde inte slutföra bedömningen. Försök igen för att fortsätta."));
        }
    }

    static String readCv(ApplicationDocumentStore.Content content) throws IOException {
        if (content.body() != null) return content.body().strip();
        if (content.pdf() == null) return "";
        try (var pdf = Loader.loadPDF(content.pdf())) {
            var stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            String text = stripper.getText(pdf).strip();
            int limit = ApplicationDocumentStore.MAX_TEXT_LENGTH;
            if (text.length() <= limit) return text;
            return text.substring(0, Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit);
        }
    }

    private void finish(String message) {
        var current = progress;
        progress = new Progress(false, message, current.ranked(), current.pending(),
                current.incompleteSources(), current.updatedAt(), current.startedAt(), Instant.now());
    }

    @PreDestroy
    void shutdown() { worker.shutdownNow(); }

    record RankingContext(String key, String preferences, List<ExperienceProfileStore.Experience> facts) {}

    record Progress(boolean running, String message, int ranked, int pending,
                    List<String> incompleteSources, Instant updatedAt, Instant startedAt, Instant finishedAt) {}
}
