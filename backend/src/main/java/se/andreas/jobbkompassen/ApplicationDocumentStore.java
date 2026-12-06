package se.andreas.jobbkompassen;

import java.sql.Types;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class ApplicationDocumentStore {
    static final int MAX_TEXT_LENGTH = 20000;
    static final int MAX_TITLE_LENGTH = 200;
    private final JdbcClient jdbc;

    ApplicationDocumentStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<Document> list() {
        return jdbc.sql("""
                SELECT id, kind, title, (pdf IS NOT NULL) AS has_pdf
                FROM application_document ORDER BY id DESC
                """).query(Document.class).list();
    }

    Document insert(Kind kind, String title, byte[] pdf, String body) {
        return jdbc.sql("""
                INSERT INTO application_document (kind, title, pdf, body) VALUES (:kind, :title, :pdf, :body)
                RETURNING id, kind, title, (pdf IS NOT NULL) AS has_pdf
                """).param("kind", kind.name()).param("title", title)
                .param("pdf", pdf, Types.BINARY).param("body", body, Types.VARCHAR)
                .query(Document.class).single();
    }

    boolean exists(long id, Kind kind) {
        return jdbc.sql("SELECT 1 FROM application_document WHERE id = :id AND kind = :kind")
                .param("id", id).param("kind", kind.name()).query(Integer.class).optional().isPresent();
    }

    Optional<Content> findContent(long id) {
        return jdbc.sql("SELECT pdf, body FROM application_document WHERE id = :id")
                .param("id", id).query(Content.class).optional();
    }

    enum Kind { CV, COVER_LETTER }
    record Document(long id, Kind kind, String title, boolean hasPdf) {}
    record Content(byte[] pdf, String body) {}
}
