package se.andreas.jobbkompassen;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PastOrPresent;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.sql.Types;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import se.andreas.jobbkompassen.ApplicationDocumentStore.Kind;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/applications")
class ApplicationsController {
    private static final String COLUMNS = """
            id, title, employer, location, advertisement_url, applied_on, notes, status,
            reference_number, jobsearch_id AS job_search_id, cv_id, cover_letter_id
            """;
    private final JdbcClient jdbc;
    private final ApplicationDocumentStore documents;

    ApplicationsController(JdbcClient jdbc, ApplicationDocumentStore documents) {
        this.jdbc = jdbc;
        this.documents = documents;
    }

    @GetMapping
    List<Application> list() {
        return jdbc.sql("SELECT " + COLUMNS + "FROM job_application ORDER BY applied_on DESC, id DESC")
                .query(Application.class).list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    Application create(@Valid @RequestBody ApplicationInput input) {
        Application created = fields(jdbc.sql("""
                INSERT INTO job_application (title, employer, location, advertisement_url, applied_on, notes,
                    reference_number, jobsearch_id, cv_id, cover_letter_id)
                VALUES (:title, :employer, :location, :url, :date, :notes, :reference, :jobSearchId, :cvId, :coverLetterId)
                ON CONFLICT (jobsearch_id) DO NOTHING
                RETURNING
                """ + COLUMNS), input).param("jobSearchId", input.jobSearchId(), Types.VARCHAR)
                .query(Application.class).optional().orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.CONFLICT, "Det finns redan en ansökan för annonsen"));
        recordStatus(created.id(), created.status(), created.appliedOn());
        return created;
    }

    @PutMapping("/{id}")
    @Transactional
    Application update(@PathVariable long id, @Valid @RequestBody ApplicationInput input) {
        if (input.status() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Status måste anges");
        }
        Status previous = jdbc.sql("SELECT status FROM job_application WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query((rs, row) -> Status.valueOf(rs.getString("status"))).optional()
                .orElseThrow(ApplicationsController::notFound);
        Application updated = fields(jdbc.sql("""
                UPDATE job_application SET title = :title, employer = :employer, location = :location,
                    advertisement_url = :url, applied_on = :date, notes = :notes, status = :status,
                    reference_number = :reference, cv_id = :cvId, cover_letter_id = :coverLetterId
                WHERE id = :id
                RETURNING
                """ + COLUMNS), input).param("id", id).param("status", input.status().name())
                .query(Application.class).single();
        jdbc.sql("""
                UPDATE application_status_history SET changed_on = :date,
                    original_changed_on = COALESCE(original_changed_on, changed_on)
                WHERE id = (SELECT min(id) FROM application_status_history WHERE application_id = :id)
                    AND status = 'APPLIED' AND changed_on <> :date
                """).param("id", id).param("date", input.appliedOn()).update();
        if (previous != updated.status()) {
            recordStatus(id, updated.status(), LocalDate.now(ZoneId.of("Europe/Stockholm")));
        }
        return updated;
    }

    @GetMapping("/{id}/history")
    List<StatusChange> history(@PathVariable long id) {
        List<StatusChange> changes = jdbc.sql("""
                SELECT id, status, changed_on, original_changed_on FROM application_status_history
                WHERE application_id = :id ORDER BY id DESC
                """).param("id", id).query(StatusChange.class).list();
        if (changes.isEmpty()) throw notFound();
        return changes;
    }

    void recordMailRejection(long id, LocalDate date) {
        var application = jdbc.sql("""
                SELECT status, applied_on FROM job_application WHERE id = :id FOR UPDATE
                """).param("id", id).query(MailApplicationState.class).optional()
                .orElseThrow(ApplicationsController::notFound);
        if (application.status() == Status.REJECTED) return;
        boolean newerStatus = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM application_status_history
                    WHERE application_id = :id AND changed_on > :date)
                """).param("id", id).param("date", date).query(Boolean.class).single();
        if (date.isBefore(application.appliedOn()) || newerStatus) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Beskedet är äldre än ansökan eller dess senaste status");
        }
        jdbc.sql("UPDATE job_application SET status = 'REJECTED' WHERE id = :id").param("id", id).update();
        recordStatus(id, Status.REJECTED, date);
    }

    record MailApplicationState(Status status, LocalDate appliedOn) {}

    private void recordStatus(long id, Status status, LocalDate date) {
        jdbc.sql("""
                INSERT INTO application_status_history (application_id, status, changed_on)
                VALUES (:id, :status, :date)
                """).param("id", id).param("status", status.name()).param("date", date).update();
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Ansökan finns inte");
    }

    private JdbcClient.StatementSpec fields(JdbcClient.StatementSpec sql, ApplicationInput input) {
        requireDocument(input.cvId(), Kind.CV);
        requireDocument(input.coverLetterId(), Kind.COVER_LETTER);
        String url = httpUrl(input.advertisementUrl());
        Long coverLetterId = resolveCoverLetter(input);
        return sql.param("title", input.title().strip())
                .param("employer", input.employer().strip())
                .param("location", input.location() == null ? "" : input.location().strip())
                .param("url", url)
                .param("date", input.appliedOn())
                .param("notes", input.notes() == null ? "" : input.notes().strip())
                .param("reference", input.referenceNumber() == null ? "" : input.referenceNumber().strip())
                .param("cvId", input.cvId(), Types.BIGINT).param("coverLetterId", coverLetterId, Types.BIGINT);
    }

    private Long resolveCoverLetter(ApplicationInput input) {
        if (input.coverLetterText() == null || input.coverLetterText().isBlank()) return input.coverLetterId();
        if (input.coverLetterId() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Välj ett sparat brev eller ange text");
        }
        String jobTitle = input.title().replaceAll("\\p{Cc}", " ").strip();
        String title = jobTitle.isEmpty() ? "Personligt brev" : "Brev – " + jobTitle;
        if (title.length() > ApplicationDocumentStore.MAX_TITLE_LENGTH) {
            int end = ApplicationDocumentStore.MAX_TITLE_LENGTH;
            if (Character.isHighSurrogate(title.charAt(end - 1))) end--;
            title = title.substring(0, end).stripTrailing();
        }
        return documents.insert(Kind.COVER_LETTER, title, null, input.coverLetterText().strip()).id();
    }

    private void requireDocument(Long id, Kind kind) {
        if (id != null && !documents.exists(id, kind)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Dokumentet saknas eller har fel typ");
        }
    }

    private static String httpUrl(String value) {
        if (value == null || value.isBlank()) return "";
        try {
            URI uri = URI.create(value.strip());
            if (uri.getHost() != null && uri.getUserInfo() == null &&
                    ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
                return uri.toString();
            }
        } catch (IllegalArgumentException ignored) {
            // The same client error applies to a malformed or disallowed URL.
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ogiltig annonslänk");
    }

    enum Status { APPLIED, REJECTED, INTERVIEW, IN_PROGRESS }

    record StatusChange(long id, Status status, LocalDate changedOn, LocalDate originalChangedOn) {}

    record ApplicationInput(
            @NotBlank @Size(max = 200) String title,
            @NotBlank @Size(max = 200) String employer,
            @Size(max = 200) String location,
            @Size(max = 2048) String advertisementUrl,
            @NotNull @PastOrPresent LocalDate appliedOn,
            @Size(max = 2000) String notes, Status status,
            @Size(max = 120) String referenceNumber,
            @Pattern(regexp = "[A-Za-z0-9_-]{1,100}") String jobSearchId, Long cvId, Long coverLetterId,
            @Size(max = ApplicationDocumentStore.MAX_TEXT_LENGTH) String coverLetterText) {}

    record Application(long id, String title, String employer, String location, String advertisementUrl,
                       LocalDate appliedOn, String notes, Status status, String referenceNumber, String jobSearchId,
                       Long cvId, Long coverLetterId) {}
}
