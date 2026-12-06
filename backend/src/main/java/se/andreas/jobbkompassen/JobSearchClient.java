package se.andreas.jobbkompassen;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriBuilder;

@Component
class JobSearchClient {
    private static final String GOTLAND_MUNICIPALITY = "Ft9P_E8F_VLJ";
    private static final String IT_OCCUPATION_FIELD = "apaJ_2ja_LuF";
    private static final int PAGE_SIZE = 100;
    private static final int MAX_OFFSET = 2000;
    private static final String FIELDS = "total{value},hits{id,headline,webpage_url,publication_date,application_deadline,"
            + "employer{name},workplace_address{municipality_concept_id},occupation_field{concept_id,label}}";

    private final RestClient jobSearch;

    @Autowired
    JobSearchClient(RestClient.Builder builder) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(6));
        jobSearch = builder.baseUrl("https://jobsearch.api.jobtechdev.se").requestFactory(factory).build();
    }

    JobSearchClient(RestClient jobSearch) {
        this.jobSearch = jobSearch;
    }

    SearchResult search(String q) {
        String query = q.strip();
        if (query.length() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sökordet får vara högst 100 tecken.");
        }

        try {
            Map<String, JobAd> jobs = new LinkedHashMap<>();
            SearchPage page = fetchPage(query, 0);
            addGotlandJobs(jobs, page.hits());
            int total = page.total().value();
            for (int offset = PAGE_SIZE; offset < total && offset <= MAX_OFFSET; offset += PAGE_SIZE) {
                addGotlandJobs(jobs, fetchPage(query, offset).hits());
            }
            return new SearchResult(List.copyOf(jobs.values()), total > MAX_OFFSET + PAGE_SIZE);
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Kunde inte läsa annonser från JobSearch.");
        }
    }

    FullAdvertisement advertisement(String id) {
        if (!id.matches("[A-Za-z0-9_-]{1,100}")) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }

        Hit ad;
        try {
            ad = jobSearch.get().uri("/ad/{id}", id).retrieve().body(Hit.class);
        } catch (HttpClientErrorException.NotFound exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Annonsen finns inte längre.");
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Kunde inte läsa annonsen från JobSearch.");
        }
        if (ad == null || !id.equals(ad.id()) || !isGotland(ad.workplaceAddress())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return new FullAdvertisement(summary(ad), ad.description() == null ? null : ad.description().text(),
                ad.applicationDetails() == null ? null : safeLink(ad.applicationDetails().url()));
    }

    private SearchPage fetchPage(String q, int offset) {
        SearchPage page = jobSearch.get()
                .uri(builder -> searchUri(builder, q, offset))
                .header("X-Fields", FIELDS)
                .retrieve()
                .body(SearchPage.class);
        if (page == null || page.total() == null || page.hits() == null) {
            throw new RestClientException("Ofullständigt svar från JobSearch");
        }
        return page;
    }

    private URI searchUri(UriBuilder builder, String q, int offset) {
        builder.path("/search")
                .queryParam("municipality", GOTLAND_MUNICIPALITY)
                .queryParam("resdet", "brief")
                .queryParam("sort", "id")
                .queryParam("limit", PAGE_SIZE)
                .queryParam("offset", offset);
        return q.isEmpty() ? builder.build() : builder.queryParam("q", "{q}").build(q);
    }

    private void addGotlandJobs(Map<String, JobAd> jobs, List<Hit> hits) {
        for (Hit hit : hits) {
            if (hit.id() == null || !isGotland(hit.workplaceAddress())) {
                continue;
            }
            jobs.putIfAbsent(hit.id(), summary(hit));
        }
    }

    private JobAd summary(Hit hit) {
        OccupationField field = hit.occupationField();
        return new JobAd(hit.id(), hit.headline(), hit.employer() == null ? null : hit.employer().name(),
                hit.publicationDate(), hit.applicationDeadline(), field == null ? null : field.label(),
                field != null && IT_OCCUPATION_FIELD.equals(field.conceptId()), safeLink(hit.webpageUrl()));
    }

    private boolean isGotland(WorkplaceAddress address) {
        return address != null && GOTLAND_MUNICIPALITY.equals(address.municipalityConceptId());
    }

    private String safeLink(String url) {
        if (url == null) {
            return null;
        }
        try {
            URI link = URI.create(url);
            return "https".equalsIgnoreCase(link.getScheme()) && link.getHost() != null ? url : null;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    record SearchResult(List<JobAd> jobs, boolean truncated) {}
    record JobAd(String id, String title, String employer, String publicationDate, String applicationDeadline,
                 String occupationField, boolean it, String advertisementUrl) {}
    record FullAdvertisement(JobAd job, String text, String applicationUrl) {}

    private record SearchPage(Total total, List<Hit> hits) {}
    private record Total(int value) {}
    private record Employer(String name) {}
    private record Description(String text) {}
    private record ApplicationDetails(String url) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    private record Hit(String id, String headline, String webpageUrl, String publicationDate,
                       String applicationDeadline, Employer employer, WorkplaceAddress workplaceAddress,
                       OccupationField occupationField, Description description, ApplicationDetails applicationDetails) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    private record WorkplaceAddress(String municipalityConceptId) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    private record OccupationField(String conceptId, String label) {}
}
