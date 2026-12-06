package se.andreas.jobbkompassen;

import java.time.LocalTime;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class AutomationSettings {
    private final JdbcClient jdbc;
    private final String mailCron;
    private final String mailFolder;

    AutomationSettings(JdbcClient jdbc, @Value("${JOB_MAIL_CRON:0 0 8-21 * * *}") String mailCron,
                       @Value("${JOB_MAIL_FOLDER:Jobb}") String mailFolder) {
        this.jdbc = jdbc;
        this.mailCron = mailCron;
        this.mailFolder = mailFolder;
    }

    TelegramSchedule.Settings telegram() {
        var row = find("telegram").orElse(new Row(true, "08:00", ""));
        return new TelegramSchedule.Settings(row.enabled(), LocalTime.parse(row.schedule()), row.detail());
    }

    void saveTelegram(TelegramSchedule.Settings settings) {
        save("telegram", new Row(settings.enabled(), settings.time().toString(), settings.preferences()));
    }

    Mail mail() {
        var row = find("mail").orElse(new Row(!mailCron.equals("-"), mailCron.equals("-") ? "0 0 8-21 * * *" : mailCron, mailFolder));
        return new Mail(row.enabled(), row.schedule(), row.detail());
    }

    void saveMail(Mail mail) {
        save("mail", new Row(mail.enabled(), mail.cron(), mail.folder()));
    }

    private java.util.Optional<Row> find(String service) {
        return jdbc.sql("SELECT enabled, schedule, detail FROM automation_setting WHERE service = :service")
                .param("service", service).query(Row.class).optional();
    }

    private void save(String service, Row row) {
        jdbc.sql("""
                INSERT INTO automation_setting (service, enabled, schedule, detail)
                VALUES (:service, :enabled, :schedule, :detail)
                ON CONFLICT (service) DO UPDATE SET enabled = EXCLUDED.enabled,
                    schedule = EXCLUDED.schedule, detail = EXCLUDED.detail
                """).param("service", service).param("enabled", row.enabled()).param("schedule", row.schedule())
                .param("detail", row.detail()).update();
    }

    record Mail(boolean enabled, String cron, String folder) {}
    private record Row(boolean enabled, String schedule, String detail) {}
}
