package se.andreas.jobbkompassen;

import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class ChatGptController {
    private static final String JOB = ChatGptController.class.getName();
    private final ChatGptLogin login;
    private final ChatGptClient client;
    private final JdbcClient jdbc;
    private final ScreeningReviewController screeningReview;
    private final ExecutorService worker = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, new SynchronousQueue<>());

    ChatGptController(ChatGptLogin login, ChatGptClient client, JdbcClient jdbc, ScreeningReviewController screeningReview) {
        this.login = login;
        this.client = client;
        this.jdbc = jdbc;
        this.screeningReview = screeningReview;
    }

    @PostMapping(value = "/api/chatgpt/screening-reviews", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Ticket> review(HttpServletRequest request, @RequestBody ScreeningReviewController.ExportRequest input) throws IOException {
        requireLoopback(request);
        var session = connectedSession(request);
        var material = screeningReview.export(input, request);
        return queue(session, () -> runMatch(session, access -> screeningReview.reviewWithChatGpt(session, material)));
    }

    @GetMapping("/api/chatgpt")
    ResponseEntity<Connection> status(HttpServletRequest request) {
        requireLoopback(request);
        return response(new Connection(login.connected(request.getSession(false)), ChatGptLogin.MODEL));
    }

    @PostMapping(value = "/api/chatgpt/connect", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<LoginLink> connect(HttpServletRequest request) {
        requireLoopback(request);
        try {
            return response(new LoginLink(login.start(request.getSession())));
        } catch (Exception unavailable) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Kunde inte starta ChatGPT-inloggningen");
        }
    }

    @GetMapping(value = "/auth/callback", produces = "text/plain;charset=UTF-8")
    ResponseEntity<String> callback(HttpServletRequest request, @RequestParam(required = false) String state,
                                    @RequestParam(required = false) String code,
                                    @RequestParam(name = "client_id", required = false) String clientId,
                                    @RequestParam(required = false) String error) {
        requireLoopback(request);
        boolean connected = false;
        try {
            connected = login.complete(state, error == null ? code : null, clientId);
        } catch (Exception denied) {
            // The exception and callback parameters can contain sensitive OAuth data.
        }
        return ResponseEntity.status(connected ? HttpStatus.OK : HttpStatus.BAD_REQUEST)
                .cacheControl(CacheControl.noStore()).header("Referrer-Policy", "no-referrer")
                .body(connected ? "ChatGPT är anslutet. Stäng fliken och gå tillbaka till Jobbkompassen."
                        : "Anslutningen slutfördes inte. Gå tillbaka till Jobbkompassen och försök igen.");
    }

    @PostMapping(value = "/api/chatgpt/disconnect", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Connection> disconnect(HttpServletRequest request) {
        requireLoopback(request);
        var session = request.getSession(false);
        if (session != null) {
            synchronized (session.getServletContext()) {
                var running = (Job) session.getAttribute(JOB);
                if (running != null) running.future().cancel(true);
                session.removeAttribute(JOB);
            }
            login.disconnect(session);
        }
        return response(new Connection(false, ChatGptLogin.MODEL));
    }

    @PostMapping(value = "/api/chatgpt/matches", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Ticket> match(HttpServletRequest request, @Valid @RequestBody MatchInput input) {
        requireLoopback(request);
        var session = connectedSession(request);
        var urls = input.lookupUrls().stream().distinct().map(ChatGptController::publicUrl).toList();
        List<ChatGptClient.DocumentInput> documents = new ArrayList<>();
        for (long id : input.documentIds().stream().distinct().toList()) {
            documents.add(jdbc.sql("SELECT id, pdf, body FROM application_document WHERE id = :id").param("id", id)
                    .query(ChatGptClient.DocumentInput.class).optional()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ett dokument finns inte längre")));
        }
        return queue(session, () -> runMatch(session, access -> client.match(access, input.instructions(), input.payload(), documents, urls)));
    }

    @PostMapping(value = "/api/chatgpt/probe", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Ticket> probe(HttpServletRequest request) {
        requireLoopback(request);
        var session = connectedSession(request);
        return queue(session, () -> runMatch(session, access -> {
            client.probe(access);
            return null;
        }));
    }

    private HttpSession connectedSession(HttpServletRequest request) {
        var session = request.getSession(false);
        if (!login.connected(session)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Anslut ChatGPT först");
        return session;
    }

    private ResponseEntity<Ticket> queue(HttpSession session, Callable<Result> task) {
        synchronized (session.getServletContext()) {
            var previous = (Job) session.getAttribute(JOB);
            if (previous != null && !previous.future().isDone()) throw new ResponseStatusException(HttpStatus.CONFLICT);
            var id = UUID.randomUUID();
            try {
                var future = worker.submit(task);
                session.setAttribute(JOB, new Job(id, future));
                return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(new Ticket(id));
            } catch (RejectedExecutionException unavailable) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            }
        }
    }

    private Result runMatch(HttpSession session, ChatRequest request) {
        try {
            var access = login.access(session);
            if (access == null) return new Result("reconnect", null);
            return new Result("done", request.send(access));
        } catch (ChatGptClient.MatchFailure failure) {
            if (failure.category == ChatGptClient.Failure.RECONNECT) login.disconnect(session);
            return new Result(failure.category.name().toLowerCase(java.util.Locale.ROOT), null, failure.reference());
        } catch (java.net.http.HttpTimeoutException timeout) {
            return new Result("unavailable", null);
        } catch (Exception failed) {
            return new Result(login.connected(session) ? "failed" : "reconnect", null);
        }
    }

    private interface ChatRequest {
        String send(String access) throws Exception;
    }

    @GetMapping("/api/chatgpt/matches/{id}")
    ResponseEntity<Result> matchStatus(HttpServletRequest request, @PathVariable UUID id) throws Exception {
        requireLoopback(request);
        var session = request.getSession(false);
        var match = session == null ? null : (Job) session.getAttribute(JOB);
        if (match == null || !match.id().equals(id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (!match.future().isDone()) return response(new Result("running", null));
        return response(match.future().get());
    }

    private static String publicUrl(String value) {
        try {
            var url = URI.create(value);
            if (List.of("https", "http").contains(url.getScheme()) && url.getHost() != null && url.getUserInfo() == null) {
                return url.toString();
            }
        } catch (IllegalArgumentException ignored) {}
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ogiltig annonslänk");
    }

    private static void requireLoopback(HttpServletRequest request) {
        if (!List.of("127.0.0.1", "localhost").contains(request.getServerName())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Öppna Jobbkompassen via localhost");
        }
    }

    private static <T> ResponseEntity<T> response(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @PreDestroy
    void close() {
        worker.shutdownNow();
    }

    record MatchInput(@NotBlank @Size(max = 12000) String instructions, @NotBlank @Size(max = 450000) String payload,
                      @NotNull @Size(min = 1, max = 20) List<@NotNull @Positive Long> documentIds,
                      @NotNull @Size(max = 11) List<@NotBlank @Size(max = 2048) String> lookupUrls) {}
    record Ticket(UUID id) {}
    record Connection(boolean connected, String model) {}
    record LoginLink(String url) {}
    record Result(String status, String text, String reference) {
        Result(String status, String text) {
            this(status, text, null);
        }
    }
    private record Job(UUID id, Future<Result> future) {}
}
