package se.andreas.jobbkompassen;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/job-mail")
class JobMailController {
    private static final int HISTORY_PAGE_SIZE = 25;
    private final OutlookJobMail outlook;
    private final JobMailSync sync;
    private final JdbcClient jdbc;
    private final ApplicationsController applications;
    private final TaskScheduler scheduler;

    JobMailController(OutlookJobMail outlook, JobMailSync sync, JdbcClient jdbc, ApplicationsController applications,
                      TaskScheduler scheduler) {
        this.outlook = outlook;
        this.sync = sync;
        this.jdbc = jdbc;
        this.applications = applications;
        this.scheduler = scheduler;
    }

    @GetMapping
    Snapshot load() {
        if (!sync.configured()) return new Snapshot(false, false, "", null, List.of());
        var reviews = jdbc.sql("""
                SELECT message_id, received_on, sender, subject, evidence, application_id,
                    assessment, match_explanation, state
                FROM job_mail_review WHERE state = 'PENDING' ORDER BY received_on DESC, message_id
                """).query(Review.class).list();
        return new Snapshot(true, outlook.connected(), sync.result(), sync.lastSuccess(), reviews);
    }

    @GetMapping("/history")
    History history(@RequestParam(defaultValue = "0") int page) {
        configured();
        if (page < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ogiltig sida");
        var rows = jdbc.sql("""
                SELECT message_id, received_on, sender, subject, evidence, application_id,
                    assessment, match_explanation, state
                FROM job_mail_review WHERE state <> 'PENDING'
                ORDER BY received_on DESC, message_id LIMIT :limit OFFSET :offset
                """).param("limit", HISTORY_PAGE_SIZE + 1).param("offset", (long) page * HISTORY_PAGE_SIZE)
                .query(Review.class).list();
        return new History(rows.stream().limit(HISTORY_PAGE_SIZE).toList(), rows.size() > HISTORY_PAGE_SIZE);
    }

    @PostMapping(path = "/connect", consumes = "application/json")
    OutlookJobMail.Login connect() {
        configured();
        try {
            return outlook.start();
        } catch (RuntimeException failure) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Microsoft-inloggningen kunde inte startas");
        }
    }

    @PostMapping(path = "/connect/finish", consumes = "application/json")
    LoginStatus finish() {
        configured();
        try {
            return new LoginStatus(outlook.finish());
        } catch (RuntimeException | IOException failure) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Microsoft-inloggningen kunde inte slutföras");
        }
    }

    @PostMapping(path = "/sync", consumes = "application/json")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void syncNow() {
        configured();
        if (!outlook.connected() || !sync.startManual(scheduler)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Outlook behöver anslutas eller en synk pågår redan");
        }
    }

    @PostMapping("/review")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void review(@RequestBody Decision decision) {
        configured();
        if (decision.messageId() == null || decision.messageId().isBlank()
                || (decision.applicationId() != null && decision.applicationId() < 1)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ogiltigt beslut");
        }
        var date = jdbc.sql("""
                SELECT received_on FROM job_mail_review WHERE message_id = :id AND state = 'PENDING' FOR UPDATE
                """).param("id", decision.messageId()).query(LocalDate.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Förslaget är redan hanterat"));
        if (decision.applicationId() != null) {
            applications.recordMailRejection(decision.applicationId(), date);
        }
        jdbc.sql("""
                UPDATE job_mail_review SET state = :state, application_id = :application
                WHERE message_id = :id
                """).param("state", decision.applicationId() == null ? "IGNORED" : "CONFIRMED")
                .param("application", decision.applicationId(), java.sql.Types.BIGINT)
                .param("id", decision.messageId()).update();
    }

    private void configured() {
        if (!sync.configured()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Jobbmejl är inte konfigurerat");
    }

    record Snapshot(boolean enabled, boolean connected, String result, Instant lastSuccess, List<Review> reviews) {}
    record Review(String messageId, LocalDate receivedOn, String sender, String subject, String evidence,
                  Long applicationId, String assessment, String matchExplanation, String state) {}
    record History(List<Review> mails, boolean nextPage) {}
    record Decision(String messageId, Long applicationId) {}
    record LoginStatus(String status) {}
}
