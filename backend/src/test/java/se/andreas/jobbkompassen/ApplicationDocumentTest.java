package se.andreas.jobbkompassen;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.datasource.url=${TEST_DB_URL:jdbc:postgresql://localhost:5433/jobbkompassen_test}")
@AutoConfigureMockMvc
@Transactional
class ApplicationDocumentTest {
    @Autowired MockMvc http;

    @Test
    void storesDocumentsAndReusesTheSameLetterAcrossApplications() throws Exception {
        byte[] pdf = "%PDF-1.7\nSynthetic test".getBytes(StandardCharsets.US_ASCII);
        Number cv = id(http.perform(multipart("/api/application-documents")
                        .file(new MockMultipartFile("file", "test.pdf", "application/pdf", pdf))
                        .param("kind", "CV").param("title", "CV 2026"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.hasPdf").value(true)).andReturn());
        Number letter = id(http.perform(multipart("/api/application-documents")
                        .param("kind", "COVER_LETTER").param("title", "Brev för testroller").param("body", "Syntetiskt brev."))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.hasPdf").value(false)).andReturn());
        http.perform(get("/api/application-documents/" + cv + "/file"))
                .andExpect(status().isOk()).andExpect(content().bytes(pdf));
        http.perform(get("/api/application-documents/" + letter + "/file"))
                .andExpect(status().isOk()).andExpect(content().string("Syntetiskt brev."));

        String input = """
                {"title":"Testutvecklare","employer":"Exempel AB","appliedOn":"2025-01-02",
                 "cvId":%d,"coverLetterId":%d}
                """;
        http.perform(post("/api/applications").contentType("application/json").content(input.formatted(cv, letter)))
                .andExpect(status().isCreated());
        http.perform(post("/api/applications").contentType("application/json").content(input.formatted(cv, letter)))
                .andExpect(status().isCreated());
        http.perform(post("/api/applications").contentType("application/json").content(input.formatted(letter, cv)))
                .andExpect(status().isBadRequest());
        http.perform(get("/api/applications")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].cvId").value(cv.intValue()))
                .andExpect(jsonPath("$[0].coverLetterId").value(letter.intValue()))
                .andExpect(jsonPath("$[1].coverLetterId").value(letter.intValue()));
    }

    @Test
    void savesPastedLettersAsSeparateVersionsWhenCreatingAndEditingAnApplication() throws Exception {
        var created = http.perform(post("/api/applications").contentType("application/json").content("""
                {"title":"Testutvecklare","employer":"Exempel AB","appliedOn":"2025-01-02",
                 "coverLetterText":"Hej!\\n\\nSyntetiskt brev."}
                """))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.coverLetterId").isNumber()).andReturn();
        String applicationUrl = "/api/applications/" + id(created);
        Number firstLetter = JsonPath.read(created.getResponse().getContentAsString(), "$.coverLetterId");

        var edited = http.perform(put(applicationUrl).contentType("application/json").content("""
                {"title":"Testutvecklare","employer":"Exempel AB","appliedOn":"2025-01-02",
                 "status":"APPLIED","coverLetterText":"Uppdaterat syntetiskt brev."}
                """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.coverLetterId").isNumber()).andReturn();
        Number secondLetter = JsonPath.read(edited.getResponse().getContentAsString(), "$.coverLetterId");

        http.perform(get("/api/application-documents/" + firstLetter + "/file"))
                .andExpect(status().isOk()).andExpect(content().string("Hej!\n\nSyntetiskt brev."));
        http.perform(get("/api/application-documents/" + secondLetter + "/file"))
                .andExpect(status().isOk()).andExpect(content().string("Uppdaterat syntetiskt brev."));
        http.perform(get("/api/application-documents"))
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(secondLetter.intValue()))
                .andExpect(jsonPath("$[0].kind").value("COVER_LETTER"))
                .andExpect(jsonPath("$[0].title").value("Brev – Testutvecklare"))
                .andExpect(jsonPath("$[0].hasPdf").value(false));
        http.perform(get(applicationUrl + "/history"))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].changedOn").value("2025-01-02"));

        http.perform(put(applicationUrl).contentType("application/json").content("""
                {"title":"Testutvecklare","employer":"Exempel AB","appliedOn":"2025-01-02",
                 "status":"APPLIED","coverLetterId":%d,"coverLetterText":"Ska inte sparas."}
                """.formatted(secondLetter)))
                .andExpect(status().isBadRequest());
        http.perform(get("/api/application-documents")).andExpect(jsonPath("$.length()").value(2));
    }

    private static Number id(MvcResult result) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }
}
