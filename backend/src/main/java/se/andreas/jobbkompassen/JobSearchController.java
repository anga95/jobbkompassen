package se.andreas.jobbkompassen;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/gotland-jobs")
class JobSearchController {
    private final JobSearchClient jobSearch;

    JobSearchController(JobSearchClient jobSearch) {
        this.jobSearch = jobSearch;
    }

    @GetMapping
    JobSearchClient.SearchResult search(@RequestParam(defaultValue = "") String q) {
        return jobSearch.search(q);
    }

    @GetMapping("/{id}")
    AdText advertisement(@PathVariable String id) {
        return new AdText(jobSearch.advertisement(id).text());
    }

    record AdText(String text) {}
}
