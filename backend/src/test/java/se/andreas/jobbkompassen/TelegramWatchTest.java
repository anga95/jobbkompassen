package se.andreas.jobbkompassen;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.scheduling.support.SimpleTriggerContext;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class TelegramWatchTest {
    private static final String SEARCH = "https://jobsearch.example/search?municipality=Ft9P_E8F_VLJ"
            + "&resdet=brief&sort=id&limit=100&offset=";
    private static final String BOT = "https://telegram.example/bot123:synthetic-token";
    private static final Instant MORNING = Instant.parse("2026-03-29T06:00:00Z");
    private static final String GOTLAND = "\"workplace_address\":{\"municipality_concept_id\":\"Ft9P_E8F_VLJ\"}";

    private final RestClient.Builder jobSearch = RestClient.builder().baseUrl("https://jobsearch.example");
    private final MockRestServiceServer source = MockRestServiceServer.bindTo(jobSearch).build();
    private final RestClient.Builder telegram = RestClient.builder().baseUrl(BOT);
    private final MockRestServiceServer recipient = MockRestServiceServer.bindTo(telegram).build();

    @Test
    void usesSavedTelegramScheduleAndClaimsOneDeliveryPerStockholmDate(@TempDir Path deliveries) {
        var sent = new ArrayList<TelegramSchedule.Settings>();
        var paused = new TelegramSchedule.Settings(false, LocalTime.of(8, 15), "Exempel");
        var active = new TelegramSchedule.Settings(true, LocalTime.of(8, 15), "Exempel");
        var first = Clock.fixed(Instant.parse("2026-03-29T06:15:25Z"), ZoneOffset.UTC);
        new TelegramSchedule(() -> paused, deliveries, first, sent::add).run();
        new TelegramSchedule(() -> active, deliveries, Clock.offset(first, java.time.Duration.ofMinutes(-1)), sent::add).run();
        assertThat(sent).isEmpty();
        new TelegramSchedule(() -> active, deliveries, first, sent::add).run();
        new TelegramSchedule(() -> active, deliveries, first, sent::add).run();
        assertThat(sent).containsExactly(active);
        var next = Clock.fixed(Instant.parse("2026-03-30T06:15:00Z"), ZoneOffset.UTC);
        new TelegramSchedule(() -> active, deliveries, next, sent::add).run();
        assertThat(sent).containsExactly(active, active);
    }

    @Test
    void prioritizesDataItWithinTheLast24HoursAcrossSummerTime() {
        source.expect(requestTo(SEARCH + "0")).andRespond(withSuccess("""
                {"total":{"value":101},"hits":[
                    {"id":"1","headline":"För gammal","publication_date":"2026-03-28T06:59:59",%s},
                    {"id":"2","headline":"På undre gränsen","publication_date":"2026-03-28T07:00:00",
                        "occupation_field":{"concept_id":"apaJ_2ja_LuF","label":"Data/IT"},%s},
                    {"id":"3","headline":"Vid sluttiden","publication_date":"2026-03-29T08:00:00",%s},
                    {"id":"7","headline":"Annan kommun","publication_date":"2026-03-29T07:45:00",
                        "workplace_address":{"municipality_concept_id":"other"}}
                ]}
                """.formatted(GOTLAND, GOTLAND, GOTLAND), MediaType.APPLICATION_JSON));
        source.expect(requestTo(SEARCH + "100")).andRespond(withSuccess("""
                {"total":{"value":101},"hits":[
                    {"id":"2","headline":"Dubblett","publication_date":"2026-03-28T07:00:00",%s},
                    {"id":"6","headline":"Ogiltigt datum","publication_date":"fel",%s},
                    {"id":"4","headline":"Testutvecklare","publication_date":"2026-03-29T05:45:00Z",
                        "employer":{"name":"Exempel AB"},"application_deadline":"2026-04-05T23:59:59",
                        "webpage_url":"https://arbetsformedlingen.se/platsbanken/annonser/4",%s}
                ]}
                """.formatted(GOTLAND, GOTLAND, GOTLAND), MediaType.APPLICATION_JSON));
        recipient.expect(requestTo(BOT + "/sendMessage"))
                .andExpect(method(HttpMethod.POST)).andExpect(jsonPath("$.chat_id").value(123456L))
                .andExpect(jsonPath("$.link_preview_options.is_disabled").value(true))
                .andExpect(jsonPath("$.text").value("""
                        Nya jobb på Gotland · senaste 24 timmarna

                        Intressanta jobb

                        På undre gränsen
                        https://arbetsformedlingen.se/platsbanken/annonser/2

                        Övrigt

                        Testutvecklare – Exempel AB
                        Sista ansökningsdag 2026-04-05
                        https://arbetsformedlingen.se/platsbanken/annonser/4"""))
                .andRespond(withSuccess("{\"ok\":true,\"result\":{\"message_id\":7}}", MediaType.APPLICATION_JSON));

        TelegramWatch.deliver(new GotlandJobDigest(new JobSearchClient(jobSearch.build())).messages(MORNING),
                new TelegramBotClient(telegram.build()), 123456L, false);

        source.verify();
        recipient.verify();
    }

    @Test
    void scheduledRunSendsMessageWhenThereAreNoAds() {
        source.expect(requestTo(SEARCH + "0"))
                .andRespond(withSuccess("{\"total\":{\"value\":0},\"hits\":[]}", MediaType.APPLICATION_JSON));
        recipient.expect(requestTo(BOT + "/sendMessage"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.text").value("Inga aktiva annonser publicerades på Gotland de senaste 24 timmarna."))
                .andRespond(withSuccess("{\"ok\":true,\"result\":{\"message_id\":7}}", MediaType.APPLICATION_JSON));

        TelegramWatch.deliver(new GotlandJobDigest(new JobSearchClient(jobSearch.build())).messages(MORNING),
                new TelegramBotClient(telegram.build()), 123456L, false);

        source.verify();
        recipient.verify();
    }

    @Test
    void usesStratasOrderingInOneNumberedList() {
        source.expect(requestTo(SEARCH + "0")).andRespond(withSuccess("""
                {"total":{"value":2},"hits":[
                  {"id":"1","headline":"Receptionist","publication_date":"2026-03-29T07:45:00",%s},
                  {"id":"2","headline":"Testutvecklare","publication_date":"2026-03-29T07:00:00",%s}
                ]}
                """.formatted(GOTLAND, GOTLAND), MediaType.APPLICATION_JSON));
        var strata = RestClient.builder().baseUrl("http://strata.example/v1");
        var ai = MockRestServiceServer.bindTo(strata).build();
        ai.expect(requestTo("http://strata.example/v1/models"))
                .andRespond(withSuccess("{\"data\":[{\"id\":\"test-model\"}]}", MediaType.APPLICATION_JSON));
        ai.expect(requestTo("http://strata.example/v1/chat/completions"))
                .andExpect(jsonPath("$.model").value("test-model"))
                .andExpect(jsonPath("$.response_format.json_schema.schema.properties.ordning.minItems").value(2))
                .andRespond(withSuccess("""
                        {"choices":[{"finish_reason":"stop","message":{"content":"{\\\"ordning\\\":[2,1]}"}}]}
                        """, MediaType.APPLICATION_JSON));

        var messages = new GotlandJobDigest(new JobSearchClient(jobSearch.build()),
                new StrataJobRanker(strata.build(), "Java och API-testning")).messages(MORNING);

        assertThat(messages).singleElement().satisfies(message -> assertThat(message)
                .contains("Rangordnat med Strata", "1. Testutvecklare", "2. Receptionist"));
        ai.verify();
        source.verify();
    }

    @Test
    void requiresNetworkResumeAfterWakePacket() {
        var wake = Instant.ofEpochSecond(100);
        var statusReceived = Instant.ofEpochSecond(130);
        assertThat(WindowsAiPower.resumeFollowedWake(0, wake, statusReceived)).isFalse();
        assertThat(WindowsAiPower.resumeFollowedWake(90_000, wake, statusReceived)).isFalse();
        assertThat(WindowsAiPower.resumeFollowedWake(100_000, wake, statusReceived)).isFalse();
        assertThat(WindowsAiPower.resumeFollowedWake(131_000, wake, statusReceived)).isFalse();
        assertThat(WindowsAiPower.resumeFollowedWake(100_100, wake, statusReceived)).isTrue();
    }

    @Test
    void schedulesAtEightInStockholmOnBothSidesOfTimeChanges() {
        assertThat(nextRun("2026-03-28T00:00:00Z")).isEqualTo("2026-03-28T07:00:00Z");
        assertThat(nextRun("2026-03-29T00:00:00Z")).isEqualTo("2026-03-29T06:00:00Z");
        assertThat(nextRun("2026-10-25T00:00:00Z")).isEqualTo("2026-10-25T07:00:00Z");
    }

    @Test
    void splitsLongListsWithoutLosingAdvertisements() {
        String hits = IntStream.range(0, 25).mapToObj(id -> """
                {"id":"ad-%02d","headline":"%s","publication_date":"2026-03-29T07:30:00",%s}
                """.formatted(id, "Utvecklare ".repeat(50), GOTLAND)).collect(Collectors.joining(","));
        source.expect(requestTo(SEARCH + "0")).andRespond(withSuccess(
                "{\"total\":{\"value\":25},\"hits\":[" + hits + "]}", MediaType.APPLICATION_JSON));

        var messages = new GotlandJobDigest(new JobSearchClient(jobSearch.build())).messages(MORNING);

        assertThat(messages).hasSizeGreaterThan(1).allSatisfy(message -> assertThat(message.length()).isLessThanOrEqualTo(4096));
        assertThat(messages).allSatisfy(message -> assertThat(message).contains("\n\nÖvrigt\n\n"));
        assertThat(String.join("\n", messages).lines().filter(line -> line.startsWith("https://")))
                .containsExactlyElementsOf(IntStream.range(0, 25)
                        .mapToObj(id -> "https://arbetsformedlingen.se/platsbanken/annonser/ad-%02d".formatted(id)).toList());
        source.verify();
    }

    @Test
    void marksManualMessageAsATestOnAnEmptyDay() {
        var bot = new TelegramBotClient(telegram.build());
        recipient.expect(requestTo(BOT + "/sendMessage"))
                .andExpect(jsonPath("$.text").value(org.hamcrest.Matchers.startsWith("Provutskick från Jobbkompassen")))
                .andRespond(withSuccess("{\"ok\":true}", MediaType.APPLICATION_JSON));

        TelegramWatch.deliver(List.of(), bot, 123456L, true);

        recipient.verify();
    }

    @Test
    void discoversOnlyAPrivateChatAndKeepsTelegramErrorsFreeOfCredentials() {
        recipient.expect(requestTo(BOT + "/getUpdates")).andRespond(withSuccess("""
                {"ok":true,"result":[{"update_id":1,"message":{"chat":{"id":-101,"type":"group"}}},
                    {"update_id":2,"message":{"chat":{"id":123456,"type":"private"}}},
                    {"update_id":3,"message":{"chat":{"id":123456,"type":"private"}}}]}
                """, MediaType.APPLICATION_JSON));
        recipient.expect(requestTo(BOT + "/sendMessage"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("synthetic-token"));
        var bot = new TelegramBotClient(telegram.build());

        assertThat(bot.findPrivateChat()).isEqualTo(123456L);
        assertThatThrownBy(() -> bot.sendMessage(123456L, "Test"))
                .isInstanceOf(TelegramBotClient.BotFailure.class)
                .hasMessage("Telegram avvisade anropet (HTTP 401).").hasNoCause();
        recipient.verify();
    }

    private Instant nextRun(String now) {
        return TelegramWatch.MORNING.nextExecution(new SimpleTriggerContext(Clock.fixed(Instant.parse(now), ZoneOffset.UTC)));
    }
}
