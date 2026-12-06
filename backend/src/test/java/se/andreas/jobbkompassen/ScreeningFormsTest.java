package se.andreas.jobbkompassen;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;

class ScreeningFormsTest {
    @Test
    void reachMeeUsesTheSavedJobIdAndKeepsChoiceAndTextQuestionsInOrder() throws Exception {
        var target = ScreeningForms.target("https://web123.reachmee.com/ext/I002/1234/main?site=6&lang=SE"
                + "&validator=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa&rmpage=job&rmjob=123");
        assertThat(target.uri().toString()).isEqualTo("https://web123.reachmee.com/ext/I002/1234/apply"
                + "?site=6&lang=SE&validator=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa&job_id=123");

        var form = ScreeningForms.parse(target, Jsoup.parse("""
                <form id="applform">
                  <label for="name">Namn</label><input id="name" name="name">
                  <fieldset><legend>Har du läst instruktionen?*</legend>
                    <label><input type="radio" name="radio_1">Jag förstår</label>
                  </fieldset>
                  <fieldset><legend>Vilka tekniker använder du?</legend>
                    <input id="java" type="checkbox" name="check_2"><label for="java">Java</label>
                    <input id="sql" type="checkbox" name="check_2"><label for="sql">SQL</label>
                  </fieldset>
                  <label for="text">Beskriv din erfarenhet *</label>
                  <textarea id="text" name="text_3" maxlength="500"></textarea>
                </form>
                """));
        assertThat(form.questions()).hasSize(3);
        assertThat(form.questions().get(0).confirmation()).isTrue();
        assertThat(form.questions().get(1).options()).containsExactly("Java", "SQL");
        assertThat(form.questions().get(1).multiple()).isTrue();
        assertThat(form.questions().get(2).title()).isEqualTo("Beskriv din erfarenhet");
        assertThat(form.questions().get(2).maxLength()).isEqualTo(500);
    }

    @Test
    void teamtailorKeepsQuestionHelpAndIgnoresApplicantFields() throws Exception {
        var target = ScreeningForms.target("https://syntetisk.teamtailor.com/jobs/123-utvecklare?utm_source=example");
        assertThat(target.uri().getPath()).isEqualTo("/jobs/123-utvecklare/applications/new");
        var form = ScreeningForms.parse(target, Jsoup.parse("""
                <form id="job-application-form">
                  <label for="email">E-post</label><input id="email" name="candidate[email]" type="email">
                  <div data-question-uuid="question">
                    <label for="answer">Vad utvecklade du?<sup data-asterisk>*</sup></label>
                    <div class="prose">Beskriv ditt bidrag.</div>
                    <textarea id="answer" name="candidate[answers_attributes][0][body]"></textarea>
                  </div>
                </form>
                """));
        assertThat(form.questions()).containsExactly(new ScreeningForms.Question(
                "Vad utvecklade du?", "Beskriv ditt bidrag.", java.util.List.of(), false, false, null));
    }

    @Test
    void rejectsInputThatWouldLeaveTheSupportedHttpsProviders() {
        assertThat(ScreeningForms.target("https://career.svenskaspel.se.example.org/jobs/123")).isNull();
        assertThat(ScreeningForms.target("https://career.svenskaspel.se:444/jobs/123")).isNull();
        assertThat(ScreeningForms.target("http://career.svenskaspel.se/jobs/123")).isNull();
        assertThat(ScreeningForms.target("https://user@career.svenskaspel.se/jobs/123")).isNull();
    }

    @Test
    void resolvesAnEmbeddedReachMeeFormFromItsPublicCustomerScript() {
        var source = URI.create("https://web123.reachmee.com/customerjs/I004-123-6.js");
        String config = "var validator = 'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb';";
        var target = ScreeningForms.embeddedForm(source, config, "321", "SE");
        assertThat(target.uri().toString()).isEqualTo("https://web123.reachmee.com/ext/I004/123/apply"
                + "?site=6&lang=SE&validator=bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb&job_id=321");
        assertThat(ScreeningForms.embeddedForm(URI.create("https://example.org/customerjs/I004-123-6.js"),
                config, "321", "SE")).isNull();
        assertThat(ScreeningForms.embeddedForm(source, config, "321&site=2", "SE")).isNull();
    }

    @Test
    void preservesTheSavedJobIdWhenResolvingAnEmployerShortLink() {
        var landing = ScreeningForms.embeddedLanding("https://tillvaxtverket.se/ledigajobb?rmpage=job&rmjob=123&utm_source=example");
        assertThat(landing.toString()).isEqualTo(
                "https://tillvaxtverket.se/tillvaxtverket/omtillvaxtverket/jobbahososs/ledigajobb.3721.html?rmpage=job&rmjob=123&rmlang=SE");
        assertThat(ScreeningForms.embeddedLanding("https://tillvaxtverket.se/ledigajobb?rmpage=job")).isNull();
    }
}
