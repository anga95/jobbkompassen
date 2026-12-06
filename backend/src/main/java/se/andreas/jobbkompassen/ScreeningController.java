package se.andreas.jobbkompassen;

import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import se.andreas.jobbkompassen.ScreeningDraftStore.Edit;
import se.andreas.jobbkompassen.ScreeningDraftStore.JobKey;
import se.andreas.jobbkompassen.ScreeningDraftStore.Saved;
import se.andreas.jobbkompassen.ScreeningDraftStore.Snapshot;

@RestController
@RequestMapping("/api")
class ScreeningController {
    private static final Logger LOG = LoggerFactory.getLogger(ScreeningController.class);
    private static final String SCREENING = "/{source:distance-jobs|saved-advertisements}/{id}/screening";
    private static final String EXPERIENCE = "/experience-profile";
    private static final String BATCH = "/screening-batch";
    private final DistanceJobStore jobs;
    private final SavedAdvertisementController savedAdvertisements;
    private final JobSearchClient jobSearch;
    private final ScreeningForms forms;
    private final ChatGptJobAssistant assistant;
    private final ApplicationDocumentStore documents;
    private final ExperienceProfileStore experiences;
    private final ScreeningDraftStore drafts;
    private final AtomicBoolean drafting = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile BatchProgress batch = new BatchProgress(false, 0, List.of());

    ScreeningController(DistanceJobStore jobs, SavedAdvertisementController savedAdvertisements,
                        JobSearchClient jobSearch, ScreeningForms forms,
                        ChatGptJobAssistant assistant, ApplicationDocumentStore documents, ExperienceProfileStore experiences,
                        ScreeningDraftStore drafts) {
        this.jobs = jobs;
        this.savedAdvertisements = savedAdvertisements;
        this.jobSearch = jobSearch;
        this.forms = forms;
        this.assistant = assistant;
        this.documents = documents;
        this.experiences = experiences;
        this.drafts = drafts;
    }

    @GetMapping(EXPERIENCE)
    List<ExperienceProfileStore.Experience> profile(HttpServletRequest request) {
        requireLoopback(request);
        return experiences.list();
    }

    @PostMapping(EXPERIENCE)
    @ResponseStatus(HttpStatus.CREATED)
    ExperienceProfileStore.Experience addExperience(@RequestBody ExperienceProfileStore.Fact fact, HttpServletRequest request) {
        requireLoopback(request);
        return experiences.add(validatedFact(fact));
    }

    @PutMapping(EXPERIENCE + "/{id}")
    ExperienceProfileStore.Experience updateExperience(@PathVariable long id,
            @RequestBody ExperienceProfileStore.Fact fact, HttpServletRequest request) {
        requireLoopback(request);
        return experiences.update(id, validatedFact(fact))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @DeleteMapping(EXPERIENCE + "/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removeExperience(@PathVariable long id, HttpServletRequest request) {
        requireLoopback(request);
        if (!experiences.delete(id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    @GetMapping(SCREENING)
    ScreeningForms.Form questions(@PathVariable String source, @PathVariable String id, HttpServletRequest request) {
        requireLoopback(request);
        var key = new JobKey(source, id);
        return form(savedJob(key), key);
    }

    @GetMapping(SCREENING + "/workspace")
    ResponseEntity<Saved> workspace(@PathVariable String source, @PathVariable String id, HttpServletRequest request) {
        requireLoopback(request);
        var key = new JobKey(source, id);
        savedJob(key);
        return ResponseEntity.of(drafts.find(key));
    }

    @PutMapping(SCREENING + "/workspace")
    Saved edit(@PathVariable String source, @PathVariable String id, @RequestBody EditRequest update,
               HttpServletRequest request) {
        requireLoopback(request);
        var key = new JobKey(source, id);
        savedJob(key);
        var previous = drafts.find(key).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!previous.revision().equals(update.revision())) throw ScreeningDraftStore.changed();
        return drafts.save(key, previous.revision(), revised(previous.snapshot(), update.number(), update.edit()), "edited");
    }

    @GetMapping(SCREENING + "/history")
    List<ScreeningDraftStore.History> history(@PathVariable String source, @PathVariable String id,
            @RequestParam(defaultValue = "0") int page, HttpServletRequest request) {
        requireLoopback(request);
        if (page < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var key = new JobKey(source, id);
        savedJob(key);
        return drafts.history(key, page);
    }

    @PostMapping(SCREENING)
    Result draft(@PathVariable String source, @PathVariable String id, @RequestBody Draft draft, HttpServletRequest request) {
        var session = assistant.requireConnection(request);
        var key = new JobKey(source, id);
        var job = savedJob(key);
        var input = new Draft(draft.cvId(), limited(draft.facts(), 6000), limited(draft.pasted(), 8000),
                validatedSupplements(draft.supplements()));
        validateCv(input.cvId());
        var form = form(job, key, input.pasted());
        if (form.questions().isEmpty() || form.questions().size() > ScreeningForms.MAX_QUESTIONS) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Ange mellan 1 och 30 urvalsfrågor.");
        }
        begin();
        try {
            String cv = readCv(input.cvId());
            var previous = drafts.find(key).orElse(null);
            return generate(key, job, form, session, cv, input, previous);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Körningen avbröts.");
        } catch (IOException failed) {
            logFailure(failed);
            var status = failed instanceof ChatGptClient.MatchFailure match ? switch (match.category) {
                case LIMIT -> HttpStatus.TOO_MANY_REQUESTS;
                case RECONNECT -> HttpStatus.UNAUTHORIZED;
                default -> HttpStatus.BAD_GATEWAY;
            } : HttpStatus.BAD_GATEWAY;
            throw new ResponseStatusException(status, ChatGptJobAssistant.failureMessage(failed,
                    "ChatGPT kunde inte ta fram utkasten."));
        } finally {
            drafting.set(false);
        }
    }

    @GetMapping(BATCH)
    BatchProgress progress(HttpServletRequest request) {
        requireLoopback(request);
        return batch;
    }

    @PostMapping(BATCH)
    @ResponseStatus(HttpStatus.ACCEPTED)
    BatchProgress start(@RequestBody BatchRequest request, HttpServletRequest http) throws IOException {
        var session = assistant.requireConnection(http);
        validateCv(request.cvId());
        var keys = selection(request.jobs());
        var selected = keys.stream().map(key -> Map.entry(key, savedJob(key))).toList();
        String cv = readCv(request.cvId());
        begin();
        var queued = new BatchProgress(true, keys.size(), List.of());
        batch = queued;
        try {
            worker.execute(() -> runBatch(selected, cv, request.cvId(), session));
        } catch (RuntimeException unavailable) {
            batch = new BatchProgress(false, keys.size(), List.of());
            drafting.set(false);
            throw unavailable;
        }
        return queued;
    }

    private void runBatch(List<Map.Entry<JobKey, Advertisement>> selected, String cv, long cvId, HttpSession session) {
        var completed = new ArrayList<BatchItem>();
        try {
            for (var entry : selected) {
                var key = entry.getKey();
                var job = entry.getValue();
                String status;
                try {
                    if (drafts.find(key).isPresent()) {
                        status = "exists";
                    } else {
                        var form = form(job, key);
                        if (form.questions().isEmpty()) {
                            status = "no_questions";
                        } else {
                            generate(key, job, form, session, cv, new Draft(cvId, "", "", List.of()), null);
                            status = "saved";
                        }
                    }
                } catch (ChatGptClient.MatchFailure failure) {
                    logFailure(failure);
                    status = switch (failure.category) {
                        case LIMIT -> "limit";
                        case RECONNECT -> "reconnect";
                        default -> "failed";
                    };
                } catch (IOException | RuntimeException failure) {
                    logFailure(failure);
                    status = "failed";
                }
                completed.add(new BatchItem(key, job.title(), status));
                batch = new BatchProgress(true, selected.size(), List.copyOf(completed));
                if (status.equals("limit") || status.equals("reconnect")) break;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException failure) {
            logFailure(failure);
        } finally {
            for (var entry : selected.subList(completed.size(), selected.size())) {
                completed.add(new BatchItem(entry.getKey(), entry.getValue().title(), "pending"));
            }
            batch = new BatchProgress(false, selected.size(), List.copyOf(completed));
            drafting.set(false);
        }
    }

    private Result generate(JobKey key, Advertisement job, ScreeningForms.Form form, HttpSession session,
            String cv, Draft input, Saved previous) throws IOException, InterruptedException {
        var result = new Result(form, assistant.draftScreening(session, job.title(), job.text(), form.questions(),
                new ChatGptJobAssistant.ScreeningMaterial(cv, input.facts(), input.supplements(), experiences.forQuestions(form.questions()))),
                ChatGptLogin.MODEL, ChatGptJobAssistant.SCREENING.version());
        // Keep the placement of approved answers when the questionnaire is unchanged.
        var edits = previous != null && previous.snapshot().result().form().questions().equals(form.questions())
                ? previous.snapshot().edits() : Map.<Integer, Edit>of();
        drafts.save(key, previous == null ? null : previous.revision(), new Snapshot(result, input, edits), "generated");
        return result;
    }

    private void validateCv(Long cvId) {
        if (cvId == null || !documents.exists(cvId, ApplicationDocumentStore.Kind.CV)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Välj ett CV från dokumentbiblioteket.");
        }
    }

    String readCv(long cvId) throws IOException {
        String cv = DistanceJobRefresh.readCv(documents.findContent(cvId).orElseThrow());
        if (cv.isBlank()) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "CV:t saknar läsbar text.");
        return cv;
    }

    private void begin() {
        if (!drafting.compareAndSet(false, true)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "En ChatGPT-körning pågår redan.");
        }
    }

    private static void logFailure(Exception failed) {
        LOG.warn("ChatGPT kunde inte förbereda urvalssvar ({})", failed.getClass().getSimpleName());
    }

    @PreDestroy
    void shutdown() { worker.shutdownNow(); }

    Advertisement savedJob(JobKey key) {
        if ("distance-jobs".equals(key.source())) {
            var ad = jobs.savedJob(key.id()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            return new Advertisement(ad.title(), ad.employer(), ad.description(), ad.applicationUrl() == null ? ad.url() : ad.applicationUrl());
        }
        if (!"saved-advertisements".equals(key.source())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var ad = savedAdvertisements.find(key.id()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return new Advertisement(ad.title(), ad.employer(), ad.text(), ad.advertisementUrl());
    }

    private ScreeningForms.Form form(Advertisement job, JobKey key, String pasted) {
        if (pasted.isBlank()) return form(job, key);
        return new ScreeningForms.Form(job.url(), pasted.lines().map(String::strip).filter(q -> !q.isBlank())
                .map(q -> new ScreeningForms.Question(q, "", List.of(), false, false, null)).toList(), null);
    }

    private ScreeningForms.Form form(Advertisement job, JobKey key) {
        String url = job.url();
        if ("saved-advertisements".equals(key.source())) {
            try {
                var ad = jobSearch.advertisement(key.id());
                if (ad.applicationUrl() != null) url = ad.applicationUrl();
            } catch (ResponseStatusException unavailable) {
                // The saved ad can outlast the source. The user can still paste questions.
            }
        }
        try {
            var form = forms.fetch(url);
            return form.url() == null ? new ScreeningForms.Form(url, form.questions(), form.note()) : form;
        } catch (IOException | IllegalArgumentException failure) {
            return new ScreeningForms.Form(url, List.of(),
                    "Formuläret kunde inte läsas. Öppna det och klistra in fritextfrågorna nedan.");
        }
    }

    static Snapshot revised(Snapshot snapshot, int number, Edit edit) {
        var questions = snapshot.result().form().questions();
        if (number < 1 || number > questions.size() || edit == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var question = questions.get(number - 1);
        String answer = limited(edit.answer(), question.maxLength() == null ? 20_000 : Math.min(20_000, question.maxLength()));
        String note = limited(edit.note(), 1000);
        var choices = edit.choices() == null ? List.<String>of() : edit.choices();
        if (question.confirmation() || !question.options().containsAll(choices)
                || choices.stream().distinct().count() != choices.size() || (!question.multiple() && choices.size() > 1)
                || (!question.options().isEmpty() && !answer.isEmpty())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Rättelsen passar inte frågan.");
        }
        var edits = new HashMap<>(snapshot.edits());
        edits.put(number, new Edit(answer, List.copyOf(choices), note));
        return new Snapshot(snapshot.result(), snapshot.input(), edits);
    }

    static List<JobKey> selection(List<JobKey> jobs) {
        if (jobs == null || jobs.isEmpty() || jobs.size() > 30
                || jobs.stream().anyMatch(key -> key == null || key.id() == null || !key.id().matches("[A-Za-z0-9_-]{1,100}")
                    || (!"distance-jobs".equals(key.source()) && !"saved-advertisements".equals(key.source())))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Välj mellan 1 och 30 sparade annonser.");
        }
        return jobs.stream().distinct().toList();
    }

    private static String limited(String input, int max) {
        if (input == null) return "";
        if (input.length() > max || input.indexOf(0) >= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Texten är för lång eller innehåller ogiltiga tecken.");
        }
        return input.strip();
    }

    static void requireLoopback(HttpServletRequest request) {
        if (!List.of("127.0.0.1", "localhost").contains(request.getServerName())
                || !List.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1").contains(request.getRemoteAddr())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    private static ExperienceProfileStore.Fact validatedFact(ExperienceProfileStore.Fact fact) {
        if (fact == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ange fråga och erfarenhet.");
        String question = limited(fact.question(), ExperienceProfileStore.MAX_QUESTION);
        String facts = limited(fact.facts(), ExperienceProfileStore.MAX_FACTS);
        if (question.isBlank() || facts.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ange fråga och erfarenhet.");
        }
        return new ExperienceProfileStore.Fact(question, facts);
    }

    private static List<ExperienceProfileStore.Fact> validatedSupplements(List<ExperienceProfileStore.Fact> supplements) {
        if (supplements == null) return List.of();
        if (supplements.size() > ScreeningForms.MAX_QUESTIONS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "För många kompletteringar.");
        }
        var validated = supplements.stream().map(ScreeningController::validatedFact).toList();
        if (validated.stream().mapToInt(fact -> fact.question().length() + fact.facts().length()).sum() > 10_000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Kompletteringarna är för långa tillsammans.");
        }
        return validated;
    }

    record Draft(Long cvId, String facts, String pasted, List<ExperienceProfileStore.Fact> supplements) {}
    record Result(ScreeningForms.Form form, List<ChatGptJobAssistant.ScreeningDraft> drafts, String model, String promptVersion) {}
    record EditRequest(UUID revision, int number, Edit edit) {}
    record BatchRequest(Long cvId, List<JobKey> jobs) {}
    record BatchProgress(boolean running, int total, List<BatchItem> completed) {}
    record BatchItem(JobKey key, String title, String status) {}
    record Advertisement(String title, String employer, String text, String url) {}
}
