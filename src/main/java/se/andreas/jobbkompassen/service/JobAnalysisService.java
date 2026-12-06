package se.andreas.jobbkompassen.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import se.andreas.jobbkompassen.ai.LmStudioClient;
import se.andreas.jobbkompassen.model.JobAssessment;
import se.andreas.jobbkompassen.model.JobRequirements;
import se.andreas.jobbkompassen.model.RequirementAssessment;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

public class JobAnalysisService {

    private final LmStudioClient ai;
    private final ObjectMapper mapper = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public JobAnalysisService(LmStudioClient ai) {
        this.ai = ai;
    }

    public JobRequirements extractRequirements(String advertisement)
        throws IOException, InterruptedException {
        if (advertisement == null || advertisement.isBlank()) {
            throw new IllegalArgumentException("Annonsen är tom");
        }

        String instructions;

        try (var stream = JobAnalysisService.class.getResourceAsStream(
                "/prompts/extract-requirements.txt"
        )) {
            if (stream == null) {
                throw new IOException("extract-requirements.txt saknas. Plats: src/main/resources/prompts/extract-requirements.txt");
            }

            instructions = new String(
                    stream.readAllBytes(),
                    StandardCharsets.UTF_8
            );
        }

        String answer = ai.chat(instructions, advertisement);
        var result = mapper.readValue(answer, JobRequirements.class);

        if (result == null
                || !validList(result.mandatory())
                || !validList(result.desirable())
                || result.location() == null
                || result.location().isBlank()
                || result.remoteWork() == null
                || result.remoteWork().isBlank()) {
            throw new IOException(
                    "AI-svaret innehåller saknade eller tomma fält."
            );
        }
        return result;
    }

    public JobAssessment assessCandidate(String profile, JobRequirements requirements
                                         ) throws IOException, InterruptedException {

        if (profile == null || profile.isBlank()) {
            throw new IllegalArgumentException("Kandidatprofilen är tom");
        }

        String instructions = readPrompt("/prompts/assessment.txt");

        String input = mapper.writeValueAsString(Map.of(
                "profile", profile,
                "mandatory", requirements.mandatory(),
                "desirable", requirements.desirable()
        ));

        String answer = ai.chat(instructions, input);
        var assessment = mapper.readValue(answer, JobAssessment.class);

        if (assessment == null) {
            throw new IOException("AI:n returnerade en tom bedömning.");
        }

        validateAssessments(
                requirements.mandatory(),
                assessment.mandatory(),
                "mandatory"
        );

        validateAssessments(
                requirements.desirable(),
                assessment.desirable(),
                "desirable"
        );
        return assessment;
    }

    public JobRequirements loadOrExtractRequirements(String advertisement)
            throws IOException, InterruptedException {

        if (advertisement == null || advertisement.isBlank()) {
            throw new IllegalArgumentException("Annonsen är tom");
        }

        String instructions = readPrompt("/prompts/extract-requirements.txt");

        var cacheInput = new LinkedHashMap<String, Object>();
        cacheInput.put("version", 1);
        cacheInput.put("model", ai.getModel());
        cacheInput.put("instructions", instructions);
        cacheInput.put("advertisement", advertisement);

        String key = sha256(mapper.writeValueAsBytes(cacheInput));
        Path cacheFile = Path.of(
                "data", "cache", "requirements", key + ".json"
        );

        System.out.println("Cachefil: " + cacheFile.toAbsolutePath());

        if (Files.exists(cacheFile)) {
            try {
                var cached = mapper.readValue(
                        cacheFile.toFile(),
                        JobRequirements.class
                );

                if (hasValidRequirements(cached)) {
                    System.out.println("Återanvänder sparad annonsanalys");
                    return cached;
                }

                System.out.println("Cacheposten är ofullständig. Analyserar igen.");
            } catch (IOException exception){
                System.out.println("Kunde inte läsa cacheposten. Analyserar igen.");
            }
        }

        var requirements = extractRequirements(advertisement);

        if (!hasValidRequirements(requirements)) {
            throw new IOException("Annonsanalysen har ogiltigt format.");
        }

        try {
            Files.createDirectories(cacheFile.getParent());

            String json = mapper.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(requirements);

            Files.writeString(
                    cacheFile,
                    json,
                    StandardCharsets.UTF_8
            );

            System.out.println("Annonsanalysen sparad i cache.");
        } catch (IOException exception){
            System.out.println("Analysen kunde inte sparas: +" + exception.getMessage());
        }

        return requirements;
    }

    private static boolean hasValidRequirements(JobRequirements value) {
        return value != null
                && validList(value.mandatory())
                && validList(value.desirable())
                && value.location() != null
                && !value.location().isBlank()
                && value.remoteWork() != null
                && !value.remoteWork().isBlank();
    }

    private static String sha256(byte[] input) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(input);

            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException exception){
            throw new IllegalStateException(
                    "Java saknar SHA-256",
                    exception
            );
        }
    }

    private static String readPrompt(String resource) throws IOException {
        try (var stream = JobAnalysisService.class.getResourceAsStream(resource)) {

            if (stream == null){
                throw new IOException("Instruktionsfil saknas: " + resource);
            }

            return new String(
                    stream.readAllBytes(),
                    StandardCharsets.UTF_8
            );
        }
    }

    public static void validateAssessments(
            List<String> expected,
            List<RequirementAssessment> actual,
            String category
    ) throws IOException {
        if (actual == null || actual.size() != expected.size()) {
            throw new IOException(
                    "Fel antal bedömningar i " + category
                    + ". Förväntade " + expected.size()
                    + ", fick " + (actual == null ? 0 : actual.size())
            );
        }


        var remaining = new HashMap<String, Integer>();
        for (String requirement : expected) {
            remaining.merge(requirement, 1, Integer::sum);
        }

        for (var item : actual) {
            if (item == null
                    || item.requirement() == null
                    || item.requirement().isBlank()
                    || item.status() == null
                    || item.support() == null
                    || item.support().isBlank()) {

                throw new IOException(
                        "Ogiltig eller ofullständig bedömning i " + category
                );
            }

            int count = remaining.getOrDefault(item.requirement(), 0);

            if (count == 0) {
                throw new IOException(
                        "AI:n ändrade, lade till eller uppdaterade ett krav: " + item.requirement()
                );
            }

            remaining.put(item.requirement(), count - 1);
        }
    }

    private static boolean validList(List<String> values) {
        return values != null
                && values.stream().allMatch(
                        value -> value != null && !value.isBlank()
        );
    }
}
