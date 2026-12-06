package se.andreas.jobbkompassen;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/saved-advertisements")
class SavedAdvertisementController {
    private static final String COLUMNS = """
            jobsearch_id AS id, title, employer, publication_date, application_deadline,
            occupation_field, is_it AS it, advertisement_url, description AS text
            """;

    private final JdbcClient jdbc;
    private final JobSearchClient jobSearch;

    SavedAdvertisementController(JdbcClient jdbc, JobSearchClient jobSearch) {
        this.jdbc = jdbc;
        this.jobSearch = jobSearch;
    }

    @GetMapping
    List<SavedAdvertisement> list() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM saved_job_ad ORDER BY saved_at DESC, jobsearch_id")
                .query(SavedAdvertisement.class).list();
    }

    @PutMapping("/{id}")
    SavedAdvertisement save(@PathVariable String id) {
        return find(id).orElseGet(() -> insert(id));
    }

    java.util.Optional<SavedAdvertisement> find(String id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM saved_job_ad WHERE jobsearch_id = :id")
                .param("id", id).query(SavedAdvertisement.class).optional();
    }

    private SavedAdvertisement insert(String id) {
        var advertisement = jobSearch.advertisement(id);
        var job = advertisement.job();
        return jdbc.sql("""
                INSERT INTO saved_job_ad (jobsearch_id, title, employer, publication_date, application_deadline,
                    occupation_field, is_it, advertisement_url, description)
                VALUES (:id, :title, :employer, :published, :deadline, :occupation, :it, :url, :description)
                ON CONFLICT (jobsearch_id) DO UPDATE SET jobsearch_id = EXCLUDED.jobsearch_id
                RETURNING
                """ + COLUMNS)
                .param("id", job.id()).param("title", job.title()).param("employer", job.employer())
                .param("published", job.publicationDate()).param("deadline", job.applicationDeadline())
                .param("occupation", job.occupationField()).param("it", job.it())
                .param("url", job.advertisementUrl()).param("description", advertisement.text())
                .query(SavedAdvertisement.class).single();
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@PathVariable String id) {
        jdbc.sql("DELETE FROM saved_job_ad WHERE jobsearch_id = :id").param("id", id).update();
    }

    record SavedAdvertisement(String id, String title, String employer, String publicationDate, String applicationDeadline,
                              String occupationField, boolean it, String advertisementUrl, String text) {}
}
