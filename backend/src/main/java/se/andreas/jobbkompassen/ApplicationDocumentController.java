package se.andreas.jobbkompassen;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import se.andreas.jobbkompassen.ApplicationDocumentStore.Content;
import se.andreas.jobbkompassen.ApplicationDocumentStore.Document;
import se.andreas.jobbkompassen.ApplicationDocumentStore.Kind;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/application-documents")
class ApplicationDocumentController {
    private static final int MAX_PDF_BYTES = 1024 * 1024;
    private final ApplicationDocumentStore documents;

    ApplicationDocumentController(ApplicationDocumentStore documents) {
        this.documents = documents;
    }

    @GetMapping
    List<Document> list() {
        return documents.list();
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    Document create(@RequestParam Kind kind, @RequestParam String title,
                    @RequestParam(required = false) MultipartFile file,
                    @RequestParam(required = false) String body) throws IOException {
        String name = title.strip();
        String content = body == null ? "" : body.strip();
        boolean hasFile = file != null && !file.isEmpty();
        if (name.isEmpty() || name.length() > ApplicationDocumentStore.MAX_TITLE_LENGTH || name.codePoints().anyMatch(Character::isISOControl)
                || hasFile == (!content.isEmpty()) || content.length() > ApplicationDocumentStore.MAX_TEXT_LENGTH
                || (hasFile && file.getSize() > MAX_PDF_BYTES)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ange ett namn och antingen PDF eller text");
        }
        byte[] pdf = hasFile ? file.getBytes() : null;
        if (hasFile && (pdf.length < 5 || !new String(pdf, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Filen måste vara en PDF");
        }
        return documents.insert(kind, name, pdf, hasFile ? null : content);
    }

    @GetMapping("/{id}/file")
    ResponseEntity<byte[]> download(@PathVariable long id) {
        Content document = documents.findContent(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Dokumentet finns inte"));
        boolean pdf = document.pdf() != null;
        var attachment = ContentDisposition.attachment()
                .filename("Dokument-" + id + (pdf ? ".pdf" : ".txt"), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, attachment.toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .body(pdf ? document.pdf() : document.body().getBytes(StandardCharsets.UTF_8));
    }
}
