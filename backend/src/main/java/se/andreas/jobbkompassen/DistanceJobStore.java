package se.andreas.jobbkompassen;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Types;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class DistanceJobStore {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    DistanceJobStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional
    void importScan(DistanceJobScanner.Scan scan) {
        for (var source : scan.sources().entrySet()) {
            if (source.getValue().warnings().isEmpty()) {
                jdbc.sql("UPDATE distance_job SET active = FALSE WHERE source = :source AND active")
                        .param("source", source.getKey()).update();
            }
        }
        for (var job : scan.jobs()) {
            jdbc.sql("""
                    INSERT INTO distance_job (id, source, advertisement, fingerprint)
                    VALUES (:id, :source, CAST(:ad AS JSONB), :fingerprint)
                    ON CONFLICT (id) DO UPDATE SET advertisement = EXCLUDED.advertisement,
                        fingerprint = EXCLUDED.fingerprint, active = TRUE
                    """).param("id", job.id()).param("source", job.source())
                    .param("ad", serialize(job)).param("fingerprint", job.fingerprint()).update();
        }
    }

    String preferences() {
        return jdbc.sql("SELECT preferences FROM distance_job_preferences WHERE singleton")
                .query(String.class).optional().orElse("");
    }

    void savePreferences(String preferences) {
        jdbc.sql("""
                INSERT INTO distance_job_preferences (singleton, preferences) VALUES (TRUE, :preferences)
                ON CONFLICT (singleton) DO UPDATE SET preferences = EXCLUDED.preferences
                """).param("preferences", preferences).update();
    }

    List<ListedJob> list(Long cvId, String contextKey) {
        return jdbc.sql("""
                SELECT job.id, job.advertisement - 'description' - 'sourceId' AS listing, job.active, job.saved,
                    COALESCE(recent.score, previous.score) AS score,
                    COALESCE(recent.reason, previous.reason) AS reason, COALESCE(recent.gap, previous.gap) AS gap,
                    CASE WHEN recent.score IS NOT NULL THEN 'ChatGPT' WHEN previous.score IS NOT NULL THEN 'Strata' END AS provider,
                    recent.model AS model
                FROM distance_job job
                LEFT JOIN distance_job_chatgpt_assessment recent ON recent.job_id = job.id AND recent.cv_id = :cvId
                    AND recent.fingerprint = job.fingerprint AND recent.context_key = :contextKey
                LEFT JOIN distance_job_assessment previous ON previous.job_id = job.id
                    AND previous.cv_id = :cvId AND previous.fingerprint = job.fingerprint
                WHERE job.active OR job.saved
                ORDER BY job.active DESC, (recent.score IS NOT NULL) DESC, score DESC NULLS LAST,
                    job.advertisement ->> 'published' DESC, job.id
                """).param("cvId", cvId, Types.BIGINT).param("contextKey", contextKey)
                .query((row, index) -> new ListedJob(row.getString("id"), listing(row.getString("listing")),
                        row.getBoolean("active"), row.getBoolean("saved"), row.getObject("score", Integer.class),
                        row.getString("reason"), row.getString("gap"), row.getString("provider"), row.getString("model"))).list();
    }

    List<Pending> pending(long cvId, String contextKey) {
        return pending(cvId, contextKey, null);
    }

    List<Pending> pending(long cvId, String contextKey, String savedId) {
        return jdbc.sql("""
                SELECT job.id, job.advertisement, job.fingerprint FROM distance_job job
                WHERE ((:savedId IS NULL AND job.active) OR (job.id = :savedId AND job.saved)) AND NOT EXISTS (
                    SELECT 1 FROM distance_job_chatgpt_assessment assessment WHERE assessment.job_id = job.id
                        AND assessment.cv_id = :cvId AND assessment.fingerprint = job.fingerprint
                        AND assessment.context_key = :contextKey
                )
                ORDER BY job.saved DESC, job.advertisement ->> 'published' DESC, job.id
                """).param("cvId", cvId).param("contextKey", contextKey).param("savedId", savedId, Types.VARCHAR)
                .query((row, index) -> new Pending(row.getString("id"),
                        advertisement(row.getString("advertisement")), row.getString("fingerprint"))).list();
    }

    @Transactional
    void assess(List<Pending> batch, long cvId, String contextKey, List<ChatGptJobAssistant.DistanceAssessment> assessments) {
        for (int index = 0; index < batch.size(); index++) {
            var job = batch.get(index);
            var assessment = assessments.get(index);
            jdbc.sql("""
                    INSERT INTO distance_job_chatgpt_assessment
                        (job_id, cv_id, fingerprint, context_key, model, prompt_version, score, reason, gap)
                    VALUES (:id, :cvId, :fingerprint, :contextKey, :model, :prompt, :score, :reason, :gap)
                    ON CONFLICT (job_id, cv_id, fingerprint, context_key) DO NOTHING
                    """).param("id", job.id()).param("cvId", cvId).param("fingerprint", job.fingerprint())
                    .param("score", assessment.score()).param("reason", assessment.reason())
                    .param("contextKey", contextKey).param("model", ChatGptLogin.MODEL)
                    .param("prompt", ChatGptJobAssistant.RANKING.version())
                    .param("gap", assessment.gap()).update();
        }
    }

    boolean setSaved(String id, boolean saved) {
        return jdbc.sql("UPDATE distance_job SET saved = :saved WHERE id = :id")
                .param("id", id).param("saved", saved).update() == 1;
    }

    Optional<DistanceJob> savedJob(String id) {
        return jdbc.sql("SELECT advertisement FROM distance_job WHERE id = :id AND saved")
                .param("id", id).query(String.class).optional().map(this::advertisement);
    }

    private String serialize(DistanceJob job) {
        try {
            return json.writeValueAsString(job);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException(invalid);
        }
    }

    private com.fasterxml.jackson.databind.JsonNode listing(String value) {
        try {
            return json.readTree(value);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException(invalid);
        }
    }

    private DistanceJob advertisement(String value) {
        try {
            return json.readValue(value, DistanceJob.class);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException(invalid);
        }
    }

    record ListedJob(String id, com.fasterxml.jackson.databind.JsonNode ad, boolean active, boolean saved,
                     Integer score, String reason, String gap, String provider, String model) {}

    record Pending(String id, DistanceJob ad, String fingerprint) {}
}
