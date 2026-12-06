package se.andreas.jobbkompassen;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import se.andreas.jobbkompassen.JobSearchClient.JobAd;

final class GotlandJobDigest implements AutoCloseable {
    static final ZoneId STOCKHOLM = ZoneId.of("Europe/Stockholm");
    private static final String HEADING = "Nya jobb på Gotland · senaste 24 timmarna";
    static final int MAX_MESSAGE_LENGTH = 4096;
    private final JobSearchClient jobSearch;
    private final StrataJobRanker ranker;
    private final SvenskaSpelDigest svenskaSpel;

    GotlandJobDigest(JobSearchClient jobSearch) {
        this(jobSearch, null);
    }

    GotlandJobDigest(JobSearchClient jobSearch, StrataJobRanker ranker) {
        this(jobSearch, ranker, null);
    }

    GotlandJobDigest(JobSearchClient jobSearch, StrataJobRanker ranker, SvenskaSpelDigest svenskaSpel) {
        this.jobSearch = jobSearch;
        this.ranker = ranker;
        this.svenskaSpel = svenskaSpel;
    }

    List<String> messages(Instant until) {
        if (svenskaSpel == null) return jobSearchMessages(until);
        var messages = new ArrayList<String>();
        try {
            messages.addAll(jobSearchMessages(until));
            if (messages.isEmpty()) messages.add(TelegramWatch.NO_ADS);
        } catch (ResponseStatusException failed) {
            System.err.println(failed.getReason());
            messages.add(HEADING + "\n\nKunde inte läsa annonser från Platsbanken.");
        }
        messages.addAll(svenskaSpel.messages());
        return List.copyOf(messages);
    }

    private List<String> jobSearchMessages(Instant until) {
        var result = jobSearch.search("");
        if (result.truncated()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "JobSearch returnerade en ofullständig lista.");
        }

        Instant since = until.minus(Duration.ofHours(24));
        var recent = result.jobs().stream()
                .map(ad -> new PublishedAd(ad, publicationTime(ad.publicationDate())))
                .filter(ad -> ad.published() != null && !ad.published().isBefore(since) && ad.published().isBefore(until))
                .sorted(Comparator.comparing((PublishedAd ad) -> !ad.job().it())
                        .thenComparing(PublishedAd::published, Comparator.reverseOrder()))
                .map(PublishedAd::job).toList();
        return messagesFor(recent);
    }

    List<String> messagesFor(List<JobAd> recent) {
        if (recent.isEmpty()) return List.of();

        if (ranker != null && recent.size() > 1) {
            try {
                var ranked = ranker.rank(recent);
                System.out.printf("Strata-listan omfattar %d annonser.%n", ranked.size());
                return format(ranked, true);
            } catch (IOException | IllegalArgumentException failed) {
                System.err.printf("Strata kunde inte rangordna alla annonser. Skickar ordinarie lista. %s%n",
                        failed.getMessage());
            }
        }
        return format(recent, false);
    }

    @Override
    public void close() {
        if (ranker != null) ranker.close();
    }

    private List<String> format(List<JobAd> ads, boolean ranked) {
        List<String> messages = new ArrayList<>();
        StringBuilder message = new StringBuilder(HEADING);
        String currentSection = "";
        for (int i = 0; i < ads.size(); i++) {
            var ad = ads.get(i);
            String section = ranked ? "Rangordnat med Strata" : ad.it() ? "Intressanta jobb" : "Övrigt";
            String entry = "\n\n" + (ranked ? (i + 1) + ". " : "") + describe(ad);
            String sectionHeading = "\n\n" + section;
            String separator = section.equals(currentSection) ? "" : sectionHeading;
            if (message.length() + separator.length() + entry.length() > MAX_MESSAGE_LENGTH) {
                messages.add(message.toString());
                message = new StringBuilder(HEADING);
                separator = sectionHeading;
            }
            message.append(separator).append(entry);
            currentSection = section;
        }
        messages.add(message.toString());
        return List.copyOf(messages);
    }

    private static Instant publicationTime(String value) {
        if (value == null) return null;
        try {
            var time = DateTimeFormatter.ISO_DATE_TIME.parseBest(value, OffsetDateTime::from, LocalDateTime::from);
            return time instanceof OffsetDateTime withOffset ? withOffset.toInstant()
                    : LocalDateTime.from(time).atZone(STOCKHOLM).toInstant();
        } catch (DateTimeParseException invalidDate) {
            return null;
        }
    }

    private static String describe(JobAd ad) {
        String title = shortText(ad.title(), 200);
        String employer = shortText(ad.employer(), 160);
        var entry = new StringBuilder(title.isEmpty() ? "Platsannons" : title);
        if (!employer.isEmpty()) entry.append(" – ").append(employer);
        String deadline = deadline(ad.applicationDeadline());
        if (!deadline.isEmpty()) entry.append("\nSista ansökningsdag ").append(deadline);
        if (ad.advertisementUrl() != null && ad.advertisementUrl().length() <= 2048) {
            entry.append('\n').append(ad.advertisementUrl());
        } else if (ad.id().matches("[A-Za-z0-9_-]{1,100}")) {
            entry.append("\nhttps://arbetsformedlingen.se/platsbanken/annonser/").append(ad.id());
        }
        return entry.toString();
    }

    private static String deadline(String value) {
        if (value == null || value.length() < 10) return "";
        try {
            return LocalDate.parse(value.substring(0, 10)).toString();
        } catch (DateTimeParseException invalidDate) {
            return "";
        }
    }

    static String shortText(String value, int limit) {
        if (value == null) return "";
        String line = value.replaceAll("[\\p{C}\\s]+", " ").strip();
        int length = line.codePointCount(0, line.length());
        return length <= limit ? line : line.substring(0, line.offsetByCodePoints(0, limit - 1)) + "…";
    }

    private record PublishedAd(JobAd job, Instant published) {}
}
