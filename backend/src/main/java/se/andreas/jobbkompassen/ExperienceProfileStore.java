package se.andreas.jobbkompassen;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class ExperienceProfileStore {
    static final int MAX_QUESTION = 4000;
    static final int MAX_FACTS = 2000;
    private static final int PROMPT_BUDGET = 10_000;
    private static final Pattern WORD = Pattern.compile("[\\p{L}0-9]{3,}");
    private final JdbcClient jdbc;

    ExperienceProfileStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<Experience> list() {
        return jdbc.sql("SELECT id, question, facts FROM experience_profile ORDER BY updated_at DESC, id DESC")
                .query(Experience.class).list();
    }

    Experience add(Fact experience) {
        return jdbc.sql("""
                INSERT INTO experience_profile (question, facts) VALUES (:question, :facts)
                RETURNING id, question, facts
                """).param("question", experience.question()).param("facts", experience.facts())
                .query(Experience.class).single();
    }

    Optional<Experience> update(long id, Fact experience) {
        return jdbc.sql("""
                UPDATE experience_profile SET question = :question, facts = :facts, updated_at = now()
                WHERE id = :id RETURNING id, question, facts
                """).param("id", id).param("question", experience.question()).param("facts", experience.facts())
                .query(Experience.class).optional();
    }

    boolean delete(long id) {
        return jdbc.sql("DELETE FROM experience_profile WHERE id = :id").param("id", id).update() == 1;
    }

    List<Experience> forQuestions(List<ScreeningForms.Question> questions) {
        var words = questions.stream().filter(question -> !question.confirmation())
                .flatMap(question -> words(question.title() + " " + question.help()).stream())
                .collect(Collectors.toSet());
        var ranked = list().stream().map(experience -> new Match(experience, words(experience.question() + " " + experience.facts())
                        .stream().filter(words::contains).count()))
                .sorted(Comparator.comparingLong(Match::score).reversed()).toList();
        var selected = new ArrayList<Experience>();
        int remaining = PROMPT_BUDGET;
        for (var match : ranked) {
            var entry = match.experience();
            int length = entry.question().length() + entry.facts().length() + 80;
            if (length <= remaining) {
                selected.add(entry);
                remaining -= length;
            }
        }
        return selected;
    }

    private static Set<String> words(String text) {
        return WORD.matcher(text.toLowerCase(Locale.ROOT)).results()
                .map(result -> result.group()).collect(Collectors.toSet());
    }

    record Experience(long id, String question, String facts) {}
    record Fact(String question, String facts) {}
    private record Match(Experience experience, long score) {}
}
