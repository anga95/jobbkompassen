package se.andreas.jobbkompassen;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.HttpStatus;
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

@RestController
@RequestMapping("/api/distance-jobs")
class DistanceJobsController {
    private final DistanceJobStore jobs;
    private final DistanceJobRefresh refresh;
    private final ApplicationDocumentStore documents;
    private final ChatGptJobAssistant assistant;

    DistanceJobsController(DistanceJobStore jobs, DistanceJobRefresh refresh, ApplicationDocumentStore documents,
                           ChatGptJobAssistant assistant) {
        this.jobs = jobs;
        this.refresh = refresh;
        this.documents = documents;
        this.assistant = assistant;
    }

    @GetMapping
    Listings list(@RequestParam(required = false) Long cvId, HttpServletRequest request) {
        // Capture progress first so a completed refresh is never returned with an older list.
        var progress = refresh.progress();
        return new Listings(jobs.list(cvId, cvId == null ? "" : refresh.rankingContext().key()),
                progress, assistant.connected(request));
    }

    @GetMapping("/preferences")
    Preferences preferences(HttpServletRequest request) {
        ScreeningController.requireLoopback(request);
        return new Preferences(jobs.preferences());
    }

    @PutMapping("/preferences")
    Preferences savePreferences(@RequestBody Preferences input, HttpServletRequest request) {
        ScreeningController.requireLoopback(request);
        if (input.text() == null || input.text().length() > 6000 || input.text().indexOf(0) >= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ange högst 6 000 tecken jobbpreferenser.");
        }
        if (refresh.progress().running()) throw new ResponseStatusException(HttpStatus.CONFLICT);
        var updated = new Preferences(input.text().strip());
        jobs.savePreferences(updated.text());
        return updated;
    }

    @PostMapping("/refresh")
    @ResponseStatus(HttpStatus.ACCEPTED)
    DistanceJobRefresh.Progress refresh(@RequestBody Refresh request, HttpServletRequest http) {
        if (request.cvId() != null && !documents.exists(request.cvId(), ApplicationDocumentStore.Kind.CV)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Välj ett CV från dokumentbiblioteket.");
        }
        var session = request.cvId() == null ? null : assistant.requireConnection(http);
        if (!refresh.start(request.cvId(), session)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "En uppdatering pågår redan.");
        }
        return refresh.progress();
    }

    @PostMapping("/{id}/assessment")
    @ResponseStatus(HttpStatus.ACCEPTED)
    DistanceJobRefresh.Progress assess(@PathVariable String id, @RequestBody Refresh request, HttpServletRequest http) {
        var session = assistant.requireConnection(http);
        if (request.cvId() == null || !documents.exists(request.cvId(), ApplicationDocumentStore.Kind.CV)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Välj ett CV från dokumentbiblioteket.");
        }
        if (jobs.savedJob(id).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (!refresh.start(request.cvId(), session, id)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "En uppdatering pågår redan.");
        }
        return refresh.progress();
    }

    @PutMapping("/{id}/saved")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void save(@PathVariable String id, @RequestBody Save request) {
        if (request.saved() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if (!jobs.setSaved(id, request.saved())) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    record Listings(List<DistanceJobStore.ListedJob> jobs, DistanceJobRefresh.Progress progress, boolean rankingConfigured) {}

    record Refresh(Long cvId) {}
    record Preferences(String text) {}

    record Save(Boolean saved) {}
}
