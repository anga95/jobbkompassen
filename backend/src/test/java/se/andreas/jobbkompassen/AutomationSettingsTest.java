package se.andreas.jobbkompassen;

import java.time.Instant;
import java.util.concurrent.ScheduledFuture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=${TEST_DB_URL:jdbc:postgresql://localhost:5433/jobbkompassen_test}",
        "JOB_MAIL_CRON=-"
})
@AutoConfigureMockMvc
@Transactional
class AutomationSettingsTest {
    @Autowired MockMvc http;
    @Autowired AutomationSettings settings;
    @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc;

    @Test
    void readsDefaultsAndPersistsValidLocalSettings() throws Exception {
        String telegram = "/api/automation-settings/telegram";
        String mail = "/api/automation-settings/mail";
        http.perform(get(telegram)).andExpect(status().isOk())
                .andExpect(jsonPath("$.time").value("08:00")).andExpect(jsonPath("$.enabled").value(true));
        http.perform(put(telegram).contentType(MediaType.APPLICATION_JSON).content("""
                {"enabled":false,"time":"09:20","preferences":"Exempel"}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.time").value("09:20"));
        http.perform(get(telegram)).andExpect(jsonPath("$.preferences").value("Exempel"))
                .andExpect(jsonPath("$.enabled").value(false));
        http.perform(put(telegram).contentType(MediaType.APPLICATION_JSON).content("""
                {"enabled":true,"time":"29:00","preferences":""}
                """)).andExpect(status().isBadRequest());
        http.perform(put(mail).contentType(MediaType.APPLICATION_JSON).content("""
                {"enabled":true,"cron":"0 20 8-18 * * *","folder":"Ansökningar"}
                """)).andExpect(status().isOk());
        http.perform(get(mail)).andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.cron").value("0 20 8-18 * * *")).andExpect(jsonPath("$.folder").value("Ansökningar"));
        http.perform(put(mail).contentType(MediaType.APPLICATION_JSON).content("""
                {"enabled":true,"cron":"ogiltig","folder":"Annat"}
                """)).andExpect(status().isBadRequest());
        assertThat(settings.mail().folder()).isEqualTo("Ansökningar");
        http.perform(get(mail).with(request -> {
            request.setRemoteAddr("192.0.2.1");
            return request;
        })).andExpect(status().isForbidden());
    }

    @Test
    void updatesAndPausesFutureMailRunsWhileLeavingManualSyncAvailable() {
        var outlook = mock(OutlookJobMail.class);
        when(outlook.configured()).thenReturn(true);
        var scheduler = mock(TaskScheduler.class);
        var previous = mock(ScheduledFuture.class);
        var replacement = mock(ScheduledFuture.class);
        doReturn(previous, replacement).when(scheduler).schedule(any(Runnable.class), any(CronTrigger.class));
        var sync = new JobMailSync(outlook, jdbc, settings, scheduler, "http://127.0.0.1:1/v1", "", "", "");
        settings.saveMail(new AutomationSettings.Mail(true, "0 0 8-21 * * *", "Jobb"));
        sync.configureSchedule();
        settings.saveMail(new AutomationSettings.Mail(true, "0 30 9-17 * * *", "Jobb"));
        sync.configureSchedule();
        verify(previous).cancel(false);
        settings.saveMail(new AutomationSettings.Mail(false, "0 30 9-17 * * *", "Jobb"));
        sync.configureSchedule();
        verify(replacement).cancel(false);
        verify(scheduler, times(2)).schedule(any(Runnable.class), any(CronTrigger.class));
        assertThat(sync.startManual(scheduler)).isTrue();
        verify(scheduler).schedule(any(Runnable.class), any(Instant.class));
    }
}
