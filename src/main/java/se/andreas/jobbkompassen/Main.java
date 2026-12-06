package se.andreas.jobbkompassen;

import se.andreas.jobbkompassen.ai.LmStudioClient;
import se.andreas.jobbkompassen.network.AiServerStartup;
import se.andreas.jobbkompassen.presentation.AssessmentPrinter;
import se.andreas.jobbkompassen.service.JobAnalysisService;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public class Main {

    public static void main(String[] args) throws Exception {
        boolean dreamJob = Arrays.asList(args).contains("--dream");

        String baseUrl = requiredEnv("LM_STUDIO_URL");

        var startup = new AiServerStartup();

        startup.ensureReady(
                baseUrl,
                requiredEnv("AI_SERVER_MAC"),
                requiredEnv("AI_SERVER_BROADCAST")
        );
        // unsloth/qwen3.6-35b-a3b@q4_k_m
        // ggml-org/qwen3.6-35b-a3b
        var ai = new LmStudioClient(
                baseUrl,
                requiredEnv("LM_STUDIO_MODEL")
        );
        var service = new JobAnalysisService(ai);

        String advertisement = Files.readString(
                Path.of("data", "advertisement.txt"),
                StandardCharsets.UTF_8
        );

        String profile = Files.readString(
                Path.of("data", "profile.txt"),
                StandardCharsets.UTF_8
        );

        long totalStart = System.nanoTime();

        System.out.println("Steg 1/2: Hämtar annonsens krav...");
        long extractionStart = System.nanoTime();

        var requirements = service.loadOrExtractRequirements(advertisement);

        double extractionSeconds = elapsedSeconds(extractionStart);

        System.out.printf(
                "%nHittade %d obligatoriska krav och %d meriter.%n",
                requirements.mandatory().size(),
                requirements.desirable().size()
        );

        System.out.println("\nSteg 2/2: Bedömer kandidatprofilen...");
        long assessmentStart = System.nanoTime();

        var assessment = service.assessCandidate(profile, requirements);

        double assessmentSeconds = elapsedSeconds(assessmentStart);

        System.out.println("\nOrt: " + requirements.location());
        System.out.println(
                "Distansarbete: " + requirements.remoteWork()
        );

        AssessmentPrinter.print(assessment, dreamJob);

        System.out.printf(
                "%nTider: annonsanalys %.1f s, "
                        + "profilbedömning %.1f s, totalt %.1f s.%n",
                extractionSeconds,
                assessmentSeconds,
                elapsedSeconds(totalStart)
        );
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Miljövariabeln " + name + " måste anges.");
        }
        return value;
    }

    private static double elapsedSeconds(long start) {
        return (System.nanoTime() - start) / 1_000_000_000.0;
    }
}
