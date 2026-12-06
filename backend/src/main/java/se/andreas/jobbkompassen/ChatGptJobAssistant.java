package se.andreas.jobbkompassen;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class ChatGptJobAssistant {
    static final Prompt RANKING = prompt("distance-jobs");
    static final Prompt SCREENING = prompt("screening-drafts");
    static final Prompt REVIEW = prompt("screening-review");
    private static final Pattern REQUIREMENTS_HEADING = Pattern.compile(
            "\\b(?:kravprofil|kvalifikationer|vi söker dig|requirements|qualifications|what you bring)\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private final ChatGptLogin login;
    private final ChatGptClient client;
    private final ObjectMapper json;

    ChatGptJobAssistant(ChatGptLogin login, ChatGptClient client, ObjectMapper json) {
        this.login = login;
        this.client = client;
        this.json = json;
    }

    boolean connected(HttpServletRequest request) {
        return login.connected(request.getSession(false));
    }

    HttpSession requireConnection(HttpServletRequest request) {
        ScreeningController.requireLoopback(request);
        if (!connected(request)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Anslut ChatGPT först.");
        return request.getSession(false);
    }

    JsonNode respond(HttpSession session, Prompt prompt, JsonNode payload, Map<String, ?> schema)
            throws IOException, InterruptedException {
        try {
            String access = login.access(session);
            if (access == null) throw new ChatGptClient.MatchFailure(ChatGptClient.Failure.RECONNECT, 401, "", "");
            String text = client.structured(access, prompt.text(), payload, prompt.name(), schema);
            return json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(text);
        } catch (JsonProcessingException invalid) {
            throw new InvalidReply("ChatGPT svarade med ogiltig JSON");
        } catch (ChatGptClient.MatchFailure rejected) {
            if (rejected.category == ChatGptClient.Failure.RECONNECT) login.disconnect(session);
            if (rejected.rejectedBatch()) {
                throw new InvalidReply("ChatGPT godtog inte gruppen");
            }
            throw rejected;
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception failed) {
            if (!login.connected(session)) throw new ChatGptClient.MatchFailure(ChatGptClient.Failure.RECONNECT, 401, "", "");
            throw new IOException("Anropet till ChatGPT misslyckades", failed);
        }
    }

    static String failureMessage(IOException failure, String fallback) {
        if (failure instanceof ChatGptClient.MatchFailure match) {
            return switch (match.category) {
                case LIMIT -> "ChatGPT:s användningsgräns nåddes. Försök igen senare.";
                case RECONNECT -> "Anslut ChatGPT igen under CV och brev.";
                default -> fallback;
            };
        }
        return fallback;
    }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Prompt prompt(String name) {
        try (var input = ChatGptJobAssistant.class.getResourceAsStream("/prompts/" + name + ".txt")) {
            if (input == null) throw new IllegalStateException("Instruktion saknas: " + name);
            String text = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            return new Prompt(name.replace('-', '_'), text, digest(text));
        } catch (IOException unavailable) {
            throw new IllegalStateException("Instruktionen kunde inte läsas: " + name, unavailable);
        }
    }

    record Prompt(String name, String text, String version) {}

    List<DistanceAssessment> assessDistanceJobs(HttpSession session, String cv, List<DistanceJob> jobs,
                                                String preferences, List<ExperienceProfileStore.Experience> facts)
            throws java.io.IOException, InterruptedException {
        var schema = Map.of("type", "object", "required", List.of("results"), "additionalProperties", false,
                "properties", Map.of("results", Map.of("type", "array", "items", Map.of(
                        "type", "object", "additionalProperties", false,
                        "required", List.of("id", "score", "reason", "gap"), "properties", Map.of(
                                "id", Map.of("type", "integer"), "score", Map.of("type", "integer"),
                                "reason", Map.of("type", "string"), "gap", Map.of("type", "string"))))));
        var listings = json.createArrayNode();
        for (int index = 0; index < jobs.size(); index++) {
            var job = jobs.get(index);
            listings.addObject().put("id", index + 1).put("titel", job.title()).put("arbetsgivare", job.employer())
                    .put("orter", String.join(", ", job.locations())).put("roll", job.role()).put("arbetsform", job.mode())
                    .put("distansvillkor", job.evidence()).put("annonstext", distanceExcerpt(job.description()));
        }
        var payload = json.createObjectNode().put("cv", cv).put("preferences", preferences);
        payload.set("experienceProfile", json.valueToTree(facts));
        payload.set("listings", listings);
        var result = respond(session, RANKING, payload, schema);
        var rows = result == null ? null : result.get("results");
        if (rows == null || !rows.isArray() || rows.size() != jobs.size()) {
            throw new InvalidReply("ChatGPT bedömde inte alla distansjobb i gruppen");
        }
        var assessments = new DistanceAssessment[jobs.size()];
        for (var row : rows) {
            int index = row.path("id").asInt(-1) - 1;
            int score = row.path("score").asInt(-1);
            String reason = GotlandJobDigest.shortText(row.path("reason").asText(), 400);
            if (!row.path("id").isInt() || index < 0 || index >= jobs.size() || assessments[index] != null
                    || !row.path("score").isInt() || score < 0 || score > 100
                    || !row.path("reason").isTextual() || reason.isBlank() || !row.path("gap").isTextual()) {
                throw new InvalidReply("ChatGPT gav en ogiltig distansjobbsbedömning");
            }
            assessments[index] = new DistanceAssessment(score, reason,
                    GotlandJobDigest.shortText(row.path("gap").asText(), 400));
        }
        return List.of(assessments);
    }

    record DistanceAssessment(int score, String reason, String gap) {}

    static final class InvalidReply extends java.io.IOException {
        InvalidReply(String reason) { super(reason); }
    }

    List<ScreeningDraft> draftScreening(HttpSession session, String title, String ad, List<ScreeningForms.Question> questions, ScreeningMaterial material)
            throws java.io.IOException, InterruptedException {
        var numbered = json.createArrayNode();
        var work = new ArrayList<Integer>();
        var drafts = new ScreeningDraft[questions.size()];
        for (int i = 0; i < questions.size(); i++) {
            var question = questions.get(i);
            numbered.addObject().put("number", i + 1).set("question", json.valueToTree(question));
            if (question.confirmation()) {
                drafts[i] = new ScreeningDraft("", List.of(), "Läs informationen och bekräfta själv i formuläret.", "", List.of());
            } else {
                work.add(i);
            }
        }
        for (int index = 0, limit = 5; index < work.size();) {
            int end = Math.min(work.size(), index + limit);
            var group = work.subList(index, end);
            try {
                var results = screeningGroup(session, title, ad, questions, numbered, material, group);
                for (int n : group) drafts[n] = results.get(n);
            } catch (InvalidReply invalid) {
                if (group.size() > 1) {
                    limit = group.size() / 2;
                    continue;
                }
                drafts[group.getFirst()] = new ScreeningDraft("", List.of(),
                        "ChatGPT gav inget läsbart svar för den här frågan.", "", List.of());
            }
            index = end;
        }
        return List.of(drafts);
    }

    private Map<Integer, ScreeningDraft> screeningGroup(HttpSession session, String title, String ad, List<ScreeningForms.Question> questions,
            JsonNode numbered, ScreeningMaterial input, List<Integer> group)
            throws java.io.IOException, InterruptedException {
        var row = Map.of("type", "object", "additionalProperties", false,
                "required", List.of("number", "answer", "choices", "note", "followUp", "experienceIds"), "properties", Map.of(
                        "number", Map.of("type", "integer"), "answer", Map.of("type", "string"),
                        "choices", Map.of("type", "array", "items", Map.of("type", "string")),
                        "note", Map.of("type", "string"), "followUp", Map.of("type", "string"),
                        "experienceIds", Map.of("type", "array", "items", Map.of("type", "integer"))));
        var schema = Map.of("type", "object", "additionalProperties", false, "required", List.of("drafts"),
                "properties", Map.of("drafts", Map.of("type", "array", "items", row)));
        var material = json.createObjectNode().put("title", title).put("ad", ad == null ? "" : distanceExcerpt(ad))
                .put("cv", input.cv()).put("confirmedFacts", input.facts());
        material.set("applicationSupplements", json.valueToTree(input.supplements()));
        material.set("experienceProfile", json.valueToTree(input.experiences()));
        material.set("questions", numbered);
        material.set("answerOnly", json.valueToTree(group.stream().map(n -> n + 1).toList()));
        JsonNode output = respond(session, SCREENING, material, schema);
        var results = new java.util.HashMap<Integer, ScreeningDraft>();
        if (output == null || !output.path("drafts").isArray()) throw new InvalidReply("Utkasten saknas.");
        for (var entry : output.path("drafts")) {
            int index = entry.path("number").asInt(0) - 1;
            if (!entry.path("number").isInt() || !group.contains(index) || results.containsKey(index)
                    || !entry.path("answer").isTextual() || !entry.path("choices").isArray()
                    || !entry.path("note").isTextual() || !entry.path("followUp").isTextual()
                    || !entry.path("experienceIds").isArray()) throw new InvalidReply("Ogiltigt utkast.");
            var question = questions.get(index);
            var choices = new ArrayList<String>();
            for (var suggestion : entry.path("choices")) {
                if (suggestion.isTextual() && question.options().contains(suggestion.textValue())
                        && !choices.contains(suggestion.textValue())) choices.add(suggestion.textValue());
            }
            if (!question.multiple() && choices.size() > 1) choices.clear();
            String answer = question.options().isEmpty() ? entry.path("answer").asText().strip() : "";
            String note = GotlandJobDigest.shortText(entry.path("note").asText(), 500);
            String followUp = GotlandJobDigest.shortText(entry.path("followUp").asText(), 500);
            if (answer.length() > (question.maxLength() == null ? 20_000 : question.maxLength())) throw new InvalidReply("Ett svar blev för långt.");
            if (!followUp.isEmpty()) {
                answer = "";
                choices.clear();
            }
            var sourceIds = new HashSet<Long>();
            entry.path("experienceIds").forEach(node -> {
                if (node.isIntegralNumber() && node.canConvertToLong()) sourceIds.add(node.longValue());
            });
            var sources = input.experiences().stream().filter(experience -> sourceIds.contains(experience.id()))
                    .map(ExperienceProfileStore.Experience::question).distinct().toList();
            if (answer.isEmpty() && choices.isEmpty() && note.isEmpty() && followUp.isEmpty()) note = "Kontrollera uppgiften själv.";
            results.put(index, new ScreeningDraft(answer, List.copyOf(choices), note, followUp, sources));
        }
        if (results.size() != group.size()) throw new InvalidReply("Några utkast saknas.");
        return results;
    }

    record ScreeningMaterial(String cv, String facts, List<ExperienceProfileStore.Fact> supplements,
                             List<ExperienceProfileStore.Experience> experiences) {}
    record ScreeningDraft(String answer, List<String> choices, String note, String followUp, List<String> experienceSources) {}

    private static String distanceExcerpt(String description) {
        String text = description.replaceAll("\\s+", " ").strip();
        int length = text.codePointCount(0, text.length());
        if (length <= 2200) return text;
        var heading = REQUIREMENTS_HEADING.matcher(text);
        String tail = text.substring(text.offsetByCodePoints(0, length - 300));
        if (heading.find()) {
            int start = heading.start();
            int available = text.codePointCount(start, text.length());
            return text.substring(0, text.offsetByCodePoints(0, 300)) + " … "
                    + text.substring(start, text.offsetByCodePoints(start, Math.min(1500, available))) + " … " + tail;
        }
        return text.substring(0, text.offsetByCodePoints(0, 1850)) + " … " + tail;
    }

}
