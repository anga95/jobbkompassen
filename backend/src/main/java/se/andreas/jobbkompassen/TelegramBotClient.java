package se.andreas.jobbkompassen;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

final class TelegramBotClient {
    private final RestClient telegram;

    TelegramBotClient(RestClient telegram) {
        this.telegram = telegram;
    }

    static TelegramBotClient connect(String token) {
        if (token == null || !token.matches("[0-9]+:[A-Za-z0-9_-]+")) {
            throw new BotFailure("Ange en giltig TELEGRAM_BOT_TOKEN från BotFather.");
        }
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(15));
        return new TelegramBotClient(RestClient.builder().baseUrl("https://api.telegram.org/bot" + token)
                .requestFactory(factory).build());
    }

    void sendMessage(long chatId, String message) {
        var response = request(() -> telegram.post().uri("/sendMessage")
                .body(Map.of("chat_id", chatId, "text", message, "link_preview_options", Map.of("is_disabled", true)))
                .retrieve().body(Acknowledgement.class));
        if (response == null || !response.ok()) {
            throw new BotFailure("Telegram bekräftade inte utskicket.");
        }
    }

    long findPrivateChat() {
        var response = request(() -> telegram.get().uri("/getUpdates").retrieve().body(Updates.class));
        if (response == null || !response.ok() || response.result() == null) {
            throw new BotFailure("Telegram returnerade ingen giltig uppdateringslista.");
        }
        var chats = response.result().stream().map(Update::message).filter(Objects::nonNull)
                .map(Message::chat).filter(Objects::nonNull)
                .filter(chat -> "private".equals(chat.type()) && chat.id() > 0)
                .map(Chat::id).distinct().toList();
        if (chats.size() != 1) {
            throw new BotFailure(chats.isEmpty() ? "Öppna botens privata chatt, skicka /start och försök igen."
                    : "Flera privata chattar hittades. Använd en egen bot för bevakningen.");
        }
        return chats.getFirst();
    }

    private static <T> T request(Supplier<T> call) {
        try {
            return call.get();
        } catch (RestClientResponseException rejected) {
            throw new BotFailure("Telegram avvisade anropet (HTTP " + rejected.getStatusCode().value() + ").");
        } catch (RestClientException unavailable) {
            // The URL in the original exception can contain the bot token.
            throw new BotFailure("Kunde inte läsa ett svar från Telegram. Kontrollera anslutningen.");
        }
    }

    private record Acknowledgement(boolean ok) {}
    private record Updates(boolean ok, List<Update> result) {}
    private record Update(Message message) {}
    private record Message(Chat chat) {}
    private record Chat(long id, String type) {}

    static final class BotFailure extends RuntimeException {
        BotFailure(String message) {
            super(message);
        }
    }
}
