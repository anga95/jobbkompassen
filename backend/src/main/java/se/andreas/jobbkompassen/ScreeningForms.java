package se.andreas.jobbkompassen;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Component;

@Component
class ScreeningForms {
    static final int MAX_QUESTIONS = 30;
    private static final String ANSWER_INPUT = "input[name^=candidate][name*=answers_attributes]";
    private static final String TEAMTAILOR_OPTIONS = ANSWER_INPUT + "[type=checkbox], " + ANSWER_INPUT + "[type=radio]";
    private static final Map<String, String> EMBEDDED_REACHMEE = Map.of(
            "www.ivo.se", "/om-ivo/arbeta-hos-oss/lediga-jobb/",
            "tillvaxtverket.se", "/tillvaxtverket/omtillvaxtverket/jobbahososs/ledigajobb.3721.html");
    private static final Pattern CUSTOMER_SCRIPT = Pattern.compile("/customerjs/(I[0-9]+)-([0-9]+)-([0-9]+)\\.js");
    private static final Pattern VALIDATOR = Pattern.compile("(?m)^\\s*var\\s+validator\\s*=\\s*['\"]([A-Fa-f0-9]{32})['\"]\\s*;");

    Form fetch(String url) throws IOException {
        var target = target(url);
        if (target == null) target = embeddedTarget(url);
        if (target == null) return new Form(null, List.of(), "Klistra in fritextfrågorna om du vill ha utkast till den här annonsen.");
        return parse(target, connection(target.uri()).get());
    }

    private static Connection connection(URI uri) {
        return Jsoup.connect(uri.toASCIIString()).followRedirects(false).timeout(8000).maxBodySize(2_000_000);
    }

    private static Target embeddedTarget(String url) throws IOException {
        var landing = embeddedLanding(url);
        if (landing == null) return null;
        var params = parameters(landing);
        String jobId = params.get("rmjob");
        String lang = params.getOrDefault("rmlang", "SE");
        for (var script : connection(landing).get().select("script[src]")) {
            URI source;
            try {
                source = https(script.absUrl("src"));
            } catch (IllegalArgumentException invalidLink) {
                continue;
            }
            if (!isCustomerScript(source)) continue;
            String config = connection(source).ignoreContentType(true).maxBodySize(100_000).execute().body();
            var target = embeddedForm(source, config, jobId, lang);
            if (target != null) return target;
        }
        return null;
    }

    static URI embeddedLanding(String url) {
        var landing = https(url);
        if (landing == null) return null;
        String host = landing.getHost().toLowerCase(Locale.ROOT);
        String canonicalPath = EMBEDDED_REACHMEE.get(host);
        boolean shortLink = host.equals("tillvaxtverket.se") && "/ledigajobb".equals(landing.getRawPath());
        if (canonicalPath == null || (!shortLink && !canonicalPath.equals(landing.getRawPath()))) return null;
        var params = parameters(landing);
        String id = params.getOrDefault("rmjob", "");
        String lang = params.getOrDefault("rmlang", "SE");
        if (!"job".equals(params.get("rmpage")) || !id.matches("[0-9]{1,12}") || !lang.matches("[A-Za-z]{2}")) return null;
        // Use the employer page with the embedded form and keep the saved advertisement's ID.
        return URI.create("https://" + host + canonicalPath + "?rmpage=job&rmjob=" + id + "&rmlang=" + lang);
    }

    private static boolean isCustomerScript(URI source) {
        return source != null && source.getHost().matches("web[0-9]+\\.reachmee\\.com")
                && source.getRawQuery() == null && CUSTOMER_SCRIPT.matcher(source.getRawPath()).matches();
    }

    static Target embeddedForm(URI script, String config, String jobId, String lang) {
        // Extract only the public ReachMee configuration value. The script is never executed.
        var source = https(script.toASCIIString());
        if (!isCustomerScript(source) || !jobId.matches("[0-9]{1,12}") || !lang.matches("[A-Za-z]{2}")) return null;
        var customer = CUSTOMER_SCRIPT.matcher(source.getRawPath());
        var validator = VALIDATOR.matcher(config);
        if (!customer.matches() || !validator.find()) return null;
        return target("https://" + source.getHost() + "/ext/" + customer.group(1) + "/" + customer.group(2)
                + "/apply?site=" + customer.group(3) + "&lang=" + lang + "&validator=" + validator.group(1) + "&job_id=" + jobId);
    }

    private static URI https(String url) {
        if (url == null) return null;
        var uri = URI.create(url);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)) return null;
        return uri;
    }

    private static Map<String, String> parameters(URI uri) {
        var parameters = new HashMap<String, String>();
        if (uri.getRawQuery() != null) {
            for (String pair : uri.getRawQuery().split("&")) {
                var parts = pair.split("=", 2);
                if (parts.length == 2) parameters.putIfAbsent(parts[0], parts[1]);
            }
        }
        return parameters;
    }

    static Target target(String url) {
        var uri = https(url);
        if (uri == null) return null;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        String path = uri.getRawPath();
        var parameters = parameters(uri);
        if (host.matches("web[0-9]+\\.reachmee\\.com") && path.matches("/ext/I[0-9]+/[0-9]+/(main|job|apply)")) {
            String id = parameters.getOrDefault(path.endsWith("/main") ? "rmjob" : "job_id", "");
            String site = parameters.getOrDefault("site", "");
            String lang = parameters.getOrDefault("lang", "");
            String validator = parameters.getOrDefault("validator", "");
            if (!id.matches("[0-9]+") || !site.matches("[0-9]+") || !lang.matches("[A-Za-z]{2}")
                    || !validator.matches("[A-Fa-f0-9]{32}")) return null;
            return new Target(URI.create("https://" + host + path.substring(0, path.lastIndexOf('/') + 1)
                    + "apply?site=" + site + "&lang=" + lang + "&validator=" + validator + "&job_id=" + id), true);
        }
        if ((host.equals("career.svenskaspel.se") || host.equals("career.nordnetab.com")
                || host.matches("[a-z0-9-]+\\.teamtailor\\.com"))
                && path.matches("/jobs/[0-9]+(?:-[a-zA-Z0-9_%.-]+)?(?:/applications/new)?/?")) {
            path = path.replaceFirst("/+$", "");
            if (!path.endsWith("/applications/new")) path += "/applications/new";
            String promotion = parameters.getOrDefault("promotion", "");
            return new Target(URI.create("https://" + host + path
                    + (promotion.matches("[A-Za-z0-9_-]+") ? "?promotion=" + promotion : "")), false);
        }
        return null;
    }

    static Form parse(Target target, Document doc) throws IOException {
        var questions = target.reachMee() ? reachMee(doc) : teamtailor(doc);
        if (questions.size() > MAX_QUESTIONS || questions.stream().mapToInt(question ->
                question.title().length() + question.help().length() +
                        question.options().stream().mapToInt(String::length).sum()).sum() > 18_000) {
            throw new IOException("Formuläret innehåller för mycket text.");
        }
        return new Form(target.uri().toString(), questions,
                questions.isEmpty() ? "Hittade inga läsbara urvalsfrågor. Kontrollera formuläret eller klistra in fritextfrågorna." : null);
    }

    private static List<Question> reachMee(Document doc) {
        var questions = new ArrayList<Question>();
        for (var element : doc.select("#applform textarea[name^=text_], #applform fieldset:has(input[name^=radio_]), "
                + "#applform fieldset:has(input[name^=check_])")) {
            if (element.tagName().equals("textarea")) {
                textQuestion(questions, doc, element, "");
            } else {
                var controls = element.select("input[name^=radio_], input[name^=check_]");
                var options = controls.stream().map(input -> label(doc, input)).filter(value -> !value.isBlank())
                        .distinct().toList();
                addChoice(questions, tidy(element.selectFirst("legend")), options,
                        "checkbox".equals(controls.first().attr("type")));
            }
        }
        return questions;
    }

    private static List<Question> teamtailor(Document doc) {
        var questions = new ArrayList<Question>();
        for (var group : doc.select("#job-application-form [data-question-uuid]")) {
            var text = group.selectFirst("textarea[name*=answers_attributes], " + ANSWER_INPUT + "[type=text], "
                    + ANSWER_INPUT + "[type=number]");
            if (text != null) {
                textQuestion(questions, doc, text, tidy(group.selectFirst(".prose")));
            } else {
                var select = group.selectFirst("select[name*=answers_attributes]");
                if (select != null) {
                    var options = select.select("option[value]").stream().filter(option -> !option.attr("value").isBlank())
                            .map(ScreeningForms::tidy).filter(option -> !option.isBlank()).toList();
                    addChoice(questions, label(doc, select), options, select.hasAttr("multiple"));
                } else {
                    var controls = group.select(TEAMTAILOR_OPTIONS);
                    var prompt = group.selectFirst("legend, [data-question-label], h2, h3, label:not(:has(input)):not([for])");
                    var options = controls.stream().map(input -> label(doc, input)).filter(value -> !value.isBlank())
                            .distinct().toList();
                    addChoice(questions, tidy(prompt), options, "true".equals(group.attr("data-question-multiple-choice")));
                }
            }
        }
        return questions;
    }

    private static String label(Document doc, Element input) {
        var wrapped = input.closest("label");
        if (wrapped != null) return tidy(wrapped);
        if (input.id().isBlank()) return "";
        for (var label : doc.select("label[for]")) {
            if (input.id().equals(label.attr("for"))) return tidy(label);
        }
        return "";
    }

    private static void textQuestion(List<Question> questions, Document doc, Element input, String help) {
        String title = label(doc, input);
        if (title.isBlank()) return;
        String limit = input.attr("maxlength");
        questions.add(new Question(title, help, List.of(), false, false,
                limit.matches("[1-9][0-9]{0,5}") ? Integer.valueOf(limit) : null));
    }

    private static void addChoice(List<Question> questions, String title, List<String> options, boolean multiple) {
        if (!title.isBlank() && !options.isEmpty()) {
            questions.add(new Question(title, "", options, multiple, options.size() == 1, null));
        }
    }

    private static String tidy(Element element) {
        if (element == null) return "";
        var copy = element.clone();
        copy.select("sup[data-asterisk], [aria-hidden=true], input").remove();
        return copy.text().replaceFirst("[* ]+$", "").strip();
    }

    record Target(URI uri, boolean reachMee) {}
    record Form(String url, List<Question> questions, String note) {}
    record Question(String title, String help, List<String> options, boolean multiple, boolean confirmation, Integer maxLength) {}
}
