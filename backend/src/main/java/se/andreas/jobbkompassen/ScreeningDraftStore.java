package se.andreas.jobbkompassen;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
class ScreeningDraftStore {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    ScreeningDraftStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    Optional<Saved> find(JobKey key) {
        return jdbc.sql("SELECT revision, payload FROM screening_draft WHERE source = :source AND ad_id = :id")
                .param("source", key.source()).param("id", key.id())
                .query((row, index) -> new Saved(row.getObject("revision", UUID.class), deserialize(row.getString("payload"))))
                .optional();
    }

    @Transactional
    Saved save(JobKey key, UUID expected, Snapshot snapshot, String event) {
        UUID version = UUID.randomUUID();
        String sql = expected == null ? """
                INSERT INTO screening_draft (source, ad_id, revision, payload) VALUES (:source, :id, :version, CAST(:payload AS JSONB))
                ON CONFLICT (source, ad_id) DO NOTHING
                """ : """
                UPDATE screening_draft SET revision = :version, payload = CAST(:payload AS JSONB)
                WHERE source = :source AND ad_id = :id AND revision = :expected
                """;
        String payload = serialize(snapshot);
        var statement = jdbc.sql(sql).param("source", key.source()).param("id", key.id())
                .param("version", version).param("payload", payload);
        if (expected != null) statement.param("expected", expected);
        if (statement.update() != 1) throw changed();
        addHistory(key, version, event, payload);
        return new Saved(version, snapshot);
    }

    @Transactional
    void saveAll(List<Pending> updates) {
        for (var update : updates) save(update.key(), update.previous().revision(), update.snapshot(), "approved");
    }

    List<History> history(JobKey key, int page) {
        return jdbc.sql("""
                SELECT revision, event, recorded_at, payload FROM screening_draft_history
                WHERE source = :source AND ad_id = :id ORDER BY id DESC LIMIT 10 OFFSET :offset
                """).param("source", key.source()).param("id", key.id()).param("offset", (long) page * 10)
                .query((row, index) -> new History(row.getObject("revision", UUID.class), row.getString("event"),
                        row.getObject("recorded_at", OffsetDateTime.class), tree(row.getString("payload")))).list();
    }

    void saveProposal(Proposal proposal) {
        addHistory(proposal.key(), proposal.revision(), "review", serialize(proposal));
    }

    private void addHistory(JobKey key, UUID revision, String event, String payload) {
        jdbc.sql("""
                INSERT INTO screening_draft_history (source, ad_id, revision, event, payload)
                VALUES (:source, :id, :revision, :event, CAST(:payload AS JSONB))
                """).param("source", key.source()).param("id", key.id()).param("revision", revision)
                .param("event", event).param("payload", payload).update();
    }

    static ResponseStatusException changed() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Utkastet har ändrats. Hämta en ny version och försök igen.");
    }

    private String serialize(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException failed) {
            throw new IllegalStateException("Kunde inte skriva urvalsutkastet", failed);
        }
    }

    private JsonNode tree(String value) {
        try {
            return json.readTree(value);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Kunde inte läsa urvalshistoriken", invalid);
        }
    }

    private Snapshot deserialize(String value) {
        try {
            return json.readValue(value, Snapshot.class);
        } catch (JsonProcessingException failed) {
            throw new IllegalStateException("Kunde inte läsa urvalsutkastet", failed);
        }
    }

    record JobKey(String source, String id) {}
    record Edit(String answer, List<String> choices, String note) {}
    record Saved(UUID revision, Snapshot snapshot) {}
    record Pending(JobKey key, Saved previous, Snapshot snapshot) {}
    record History(UUID revision, String event, OffsetDateTime recordedAt, JsonNode payload) {}
    record Proposal(JobKey key, UUID revision, String model, String promptVersion, List<ScreeningReviewController.Change> changes) {}
    record Snapshot(ScreeningController.Result result, ScreeningController.Draft input, Map<Integer, Edit> edits) {}
}
