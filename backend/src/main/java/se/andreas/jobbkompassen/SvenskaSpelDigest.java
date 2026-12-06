package se.andreas.jobbkompassen;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import se.andreas.jobbkompassen.StrataJobRanker.JobAssessment;
import se.andreas.jobbkompassen.SvenskaSpelJobs.Ad;

final class SvenskaSpelDigest {
    private static final String HEADING = "Svenska Spel · aktuella jobb";
    private final SvenskaSpelJobs jobs;
    private final Path cache;
    private final StrataJobRanker ranker;
    private final ObjectMapper json = new ObjectMapper();

    SvenskaSpelDigest(SvenskaSpelJobs jobs, Path cache, StrataJobRanker ranker) {
        this.jobs = jobs;
        this.cache = cache;
        this.ranker = ranker;
    }

    List<String> messages() {
        List<Ad> ads;
        try {
            ads = jobs.activeJobs();
        } catch (IOException failed) {
            System.err.println(failed.getMessage());
            return List.of(HEADING + "\n\nKunde inte läsa platsannonser från karriärsidan.");
        }
        if (ads.isEmpty()) return List.of(HEADING + "\n\nInga aktuella annonser.");

        Map<String, JobAssessment> assessments = new HashMap<>();
        try {
            if (ranker == null) {
                readOrAssess(ads, assessments);
            } else {
                Files.createDirectories(cache);
                try (var channel = FileChannel.open(cache.resolve(".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                     var lock = channel.lock()) {
                    readOrAssess(ads, assessments);
                }
            }
        } catch (IOException failed) {
            System.err.println("Svenska Spels bedömningar kunde inte läsas eller sparas.");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        return format(ads, assessments);
    }

    private void readOrAssess(List<Ad> ads, Map<String, JobAssessment> assessments)
            throws InterruptedException {
        for (var ad : ads) {
            Path saved = cache.resolve(ad.id() + ".json");
            try {
                if (Files.exists(saved)) {
                    var result = json.readValue(saved.toFile(), JobAssessment.class);
                    if (result == null || result.reason() == null || result.reason().isBlank()) {
                        throw new IOException("Ogiltig sparad bedömning");
                    }
                    assessments.put(ad.id(), result);
                } else if (ranker != null) {
                    var description = GotlandJobDigest.shortText(jobs.description(ad), 12000);
                    var result = ranker.assessJob(ad.title(), ad.listingDetails(), description);
                    save(saved, result);
                    assessments.put(ad.id(), result);
                }
            } catch (IOException failed) {
                System.err.printf("Bedömning saknas för Svenska Spels annons %s (%s).%n",
                        ad.id(), failed.getClass().getSimpleName());
            }
        }
    }

    private void save(Path saved, JobAssessment assessment) throws IOException {
        Path temporary = Files.createTempFile(cache, "assessment-", ".tmp");
        try {
            json.writeValue(temporary.toFile(), assessment);
            Files.move(temporary, saved, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static List<String> format(List<Ad> ads, Map<String, JobAssessment> assessments) {
        var ordered = ads.stream().sorted(Comparator.comparingInt(ad -> {
            var assessment = assessments.get(ad.id());
            return assessment == null ? 1 : assessment.matches() ? 0 : 2;
        })).toList();
        var messages = new ArrayList<String>();
        var message = new StringBuilder(HEADING);
        for (var ad : ordered) {
            var assessment = assessments.get(ad.id());
            String fit = assessment == null ? "Bedömning saknas."
                    : (assessment.matches() ? "Passar · " : "Svag match · ")
                    + GotlandJobDigest.shortText(assessment.reason(), 320);
            String details = GotlandJobDigest.shortText(ad.listingDetails(), 200);
            String entry = "\n\n" + GotlandJobDigest.shortText(ad.title(), 200)
                    + (details.isEmpty() ? "" : "\n" + details) + "\n" + fit + "\n" + ad.url();
            if (message.length() + entry.length() > GotlandJobDigest.MAX_MESSAGE_LENGTH) {
                messages.add(message.toString());
                message = new StringBuilder(HEADING);
            }
            message.append(entry);
        }
        messages.add(message.toString());
        return List.copyOf(messages);
    }
}
