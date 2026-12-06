package se.andreas.jobbkompassen;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

final class TelegramWatch {
    static final String NO_ADS = "Inga aktiva annonser publicerades på Gotland de senaste 24 timmarna.";
    static final CronTrigger MORNING = new CronTrigger("0 0 8 * * *", GotlandJobDigest.STOCKHOLM);

    private TelegramWatch() {}

    static int run(String[] args) {
        if (args.length != 1) return usage();
        try {
            return switch (args[0]) {
                case "--telegram-preview" -> {
                    try (var digest = digest(false)) {
                        System.out.println(String.join("\n\n", digest.messages(Instant.now())));
                    }
                    yield 0;
                }
                case "--telegram-chat-id" -> {
                    System.out.println(bot().findPrivateChat());
                    yield 0;
                }
                case "--telegram-power-test" -> {
                    var bot = bot();
                    long chat = chatId(System.getenv("TELEGRAM_CHAT_ID"));
                    try (var digest = digest(true)) {
                        var ads = List.of(
                                testAd("prov:1", "Javautvecklare", "Data/IT", true),
                                testAd("prov:2", "Butikssäljare", "Försäljning", false));
                        deliver(digest.messagesFor(ads).stream()
                                .map(message -> "Provutskick från Jobbkompassen · fiktiva annonser\n\n" + message)
                                .toList(), bot, chat, true);
                    }
                    yield 0;
                }
                case "--telegram-send-now", "--telegram-schedule" -> {
                    var bot = bot();
                    long chat = chatId(System.getenv("TELEGRAM_CHAT_ID"));
                    if (args[0].equals("--telegram-send-now")) {
                        send(bot, chat, true);
                    } else {
                        schedule(bot, chat);
                    }
                    yield 0;
                }
                default -> usage();
            };
        } catch (TelegramBotClient.BotFailure | ResponseStatusException | WatchFailure failed) {
            report(failed);
            return 1;
        }
    }

    private static JobSearchClient.JobAd testAd(String id, String title, String field, boolean it) {
        return new JobSearchClient.JobAd(id, title, "Fiktiv arbetsgivare", Instant.now().toString(),
                null, field, it, null);
    }

    private static void send(TelegramBotClient bot, long chatId, boolean test) {
        send(bot, chatId, test, "");
    }

    private static void send(TelegramBotClient bot, long chatId, boolean test, String preferences) {
        try (var digest = digest(true, preferences)) {
            deliver(digest.messages(Instant.now()), bot, chatId, test);
        }
    }

    static void deliver(List<String> messages, TelegramBotClient bot, long chatId, boolean test) {
        if (messages.isEmpty()) {
            System.out.println(NO_ADS);
            messages = List.of(NO_ADS);
        }
        for (String message : messages) {
            bot.sendMessage(chatId, test && message.equals(NO_ADS) ? "Provutskick från Jobbkompassen\n\n" + message : message);
        }
        System.out.printf("Telegram bekräftade %d meddelande(n).%n", messages.size());
    }

    private static void schedule(TelegramBotClient bot, long chatId) {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("telegram-watch-");
        scheduler.setErrorHandler(TelegramWatch::report);
        scheduler.initialize();
        Runtime.getRuntime().addShutdownHook(new Thread(scheduler::shutdown));
        String endpoint = System.getenv("TELEGRAM_SETTINGS_URL");
        if (endpoint == null || endpoint.isBlank()) {
            scheduler.schedule(() -> send(bot, chatId, false), MORNING);
            System.out.println("Telegram-bevakningen kör varje morgon kl. 08.00 svensk tid medan den här körningen är igång.");
        } else {
            var poll = new TelegramSchedule(TelegramSchedule.source(endpoint), cache().resolve(".telegram-deliveries"),
                    Clock.systemUTC(), settings -> send(bot, chatId, false, settings.preferences()));
            scheduler.scheduleWithFixedDelay(poll, Duration.ofSeconds(10));
        }
    }

    private static GotlandJobDigest digest(boolean allowPower) {
        return digest(allowPower, "");
    }

    private static GotlandJobDigest digest(boolean allowPower, String preferences) {
        var search = new JobSearchClient(RestClient.builder());
        StrataJobRanker ranker = ranker(allowPower, preferences);
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(15));
        var careerSite = new SvenskaSpelJobs(RestClient.builder().requestFactory(factory).build());
        Path assessments = preferences.isBlank() ? cache()
                : cache().resolve("preferences-" + UUID.nameUUIDFromBytes(preferences.getBytes(StandardCharsets.UTF_8)));
        return new GotlandJobDigest(search, ranker, new SvenskaSpelDigest(careerSite, assessments, ranker));
    }

    private static Path cache() {
        String path = System.getenv("JOBBKOMPASSEN_SVENSKA_SPEL_CACHE");
        return path == null || path.isBlank() ? Path.of(System.getProperty("user.home"), ".jobbkompassen", "svenska-spel")
                : Path.of(path);
    }

    private static StrataJobRanker ranker(boolean allowPower, String preferences) {
        String url = System.getenv("STRATA_URL");
        String profile = preferences.isBlank() ? System.getenv("STRATA_JOB_PREFERENCES") : preferences;
        if (url == null || url.isBlank() || profile == null || profile.isBlank()) {
            return null;
        }
        String target = System.getenv("STRATA_WINDOWS_SSH");
        WindowsAiPower power = null;
        if (allowPower && target != null && !target.isBlank()) {
            var directory = Path.of("/run/strata-ssh");
            power = new WindowsAiPower(target, directory, required("STRATA_WAKE_BROADCAST"),
                    required("STRATA_WAKE_MAC"));
        }
        return StrataJobRanker.connect(url, profile, power);
    }

    private static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new WatchFailure("Ange " + key + " för Windows-ai.");
        return value;
    }

    private static TelegramBotClient bot() {
        return TelegramBotClient.connect(System.getenv("TELEGRAM_BOT_TOKEN"));
    }

    private static long chatId(String value) {
        try {
            long id = Long.parseLong(value);
            if (id > 0) return id;
        } catch (NumberFormatException ignored) {
            // Missing and malformed values have the same setup instructions.
        }
        throw new WatchFailure("Ange TELEGRAM_CHAT_ID för din privata chatt. Använd --telegram-chat-id för att hitta det.");
    }

    private static void report(Throwable failed) {
        String message = switch (failed) {
            case ResponseStatusException search -> search.getReason();
            case TelegramBotClient.BotFailure bot -> bot.getMessage();
            case WatchFailure watch -> watch.getMessage();
            default -> "Bevakningen kunde inte slutföras.";
        };
        System.err.println(message);
    }

    private static int usage() {
        System.err.println("Välj --telegram-preview, --telegram-chat-id, --telegram-send-now, --telegram-power-test eller --telegram-schedule.");
        return 2;
    }

    static final class WatchFailure extends RuntimeException {
        WatchFailure(String message) {
            super(message);
        }
    }
}
