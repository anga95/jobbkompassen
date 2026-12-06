package se.andreas.jobbkompassen;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

final class SvenskaSpelJobs {
    private static final String HOST = "career.svenskaspel.se";
    static final String JOBS = "https://" + HOST + "/jobs";
    private static final String RESULTS = "[data-blocks--jobs-target=jobsListContainer]";
    private static final Pattern JOB_PATH = Pattern.compile("/jobs/([0-9]{1,30})(?:-[^/]+)?/?");
    private final RestClient website;
    private final ObjectMapper json = new ObjectMapper();

    SvenskaSpelJobs(RestClient website) {
        this.website = website;
    }

    List<Ad> activeJobs() throws IOException {
        var ads = new LinkedHashMap<String, Ad>();
        var pages = new HashSet<URI>();
        URI next = URI.create(JOBS);
        while (next != null) {
            if (!pages.add(next) || pages.size() > 30) throw new IOException("Oväntad paginering hos Svenska Spel");
            var results = load(next).selectFirst(RESULTS);
            if (results == null) throw new IOException("Svenska Spels annonslista saknas");
            var list = results.selectFirst("#jobs_list_container");
            if (list == null && results.select("h2").stream().noneMatch(heading ->
                    heading.text().equalsIgnoreCase("Inga matchande jobb"))) {
                throw new IOException("Svenska Spels annonslista har ändrat format");
            }
            if (list != null) {
                boolean validLink = false;
                for (var link : list.select("a[href]")) {
                    var url = sameSite(link.absUrl("href"));
                    if (url == null || url.getRawPath().length() > 1000 || link.text().isBlank()) continue;
                    var id = JOB_PATH.matcher(url.getPath());
                    if (id.matches()) {
                        validLink = true;
                        URI canonical = URI.create("https://" + HOST + url.getRawPath());
                        var details = link.nextElementSibling();
                        String listingDetails = details != null && details.normalName().equals("div") ? details.text() : "";
                        ads.putIfAbsent(id.group(1), new Ad(id.group(1), link.text(), canonical, listingDetails));
                    }
                }
                if (!validLink && !list.children().isEmpty()) {
                    throw new IOException("Svenska Spels annonslänkar kunde inte läsas");
                }
            }
            var more = results.selectFirst("a[rel=next][href], a[aria-label=Nästa][href]");
            next = more == null ? null : nextPage(more.absUrl("href"));
        }
        return List.copyOf(ads.values());
    }

    String description(Ad ad) throws IOException {
        for (var script : load(ad.url()).select("script[type=application/ld+json]")) {
            var posting = json.readTree(script.data());
            if (posting != null && "JobPosting".equals(posting.path("@type").asText())
                    && ad.id().equals(posting.path("identifier").path("value").asText())) {
                String text = Jsoup.parse(posting.path("description").asText()).body().text();
                if (!text.isBlank()) return text;
            }
        }
        throw new IOException("Annonsens brödtext saknas");
    }

    private Document load(URI url) throws IOException {
        try {
            var response = website.get().uri(url).accept(MediaType.TEXT_HTML).retrieve().toEntity(byte[].class);
            byte[] html = response.getBody();
            if (html == null || html.length == 0) throw new IOException("Svenska Spel returnerade en tom sida");
            var contentType = response.getHeaders().getContentType();
            var charset = contentType == null ? null : contentType.getCharset();
            return Jsoup.parse(new ByteArrayInputStream(html), charset == null ? null : charset.name(), url.toString());
        } catch (RestClientException failed) {
            throw new IOException("Svenska Spels karriärsida kunde inte hämtas", failed);
        }
    }

    private static URI nextPage(String href) throws IOException {
        URI url = sameSite(href);
        if (url == null || !"/jobs".equals(url.getPath()) || url.getRawQuery() == null) {
            throw new IOException("Ogiltig länk till nästa sida hos Svenska Spel");
        }
        return url;
    }

    private static URI sameSite(String href) {
        try {
            var uri = URI.create(href);
            return "https".equals(uri.getScheme()) && HOST.equals(uri.getHost())
                    && uri.getUserInfo() == null && uri.getPort() == -1 ? uri : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    record Ad(String id, String title, URI url, String listingDetails) {}
}
