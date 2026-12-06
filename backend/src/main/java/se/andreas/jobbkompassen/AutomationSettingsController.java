package se.andreas.jobbkompassen;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalTime;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/automation-settings")
class AutomationSettingsController {
    private final AutomationSettings settings;
    private final JobMailSync mailSync;

    AutomationSettingsController(AutomationSettings settings, JobMailSync mailSync) {
        this.settings = settings;
        this.mailSync = mailSync;
    }

    @GetMapping("/telegram")
    TelegramSchedule.Settings telegram(HttpServletRequest request) {
        ScreeningController.requireLoopback(request);
        return settings.telegram();
    }

    @PutMapping("/telegram")
    TelegramSchedule.Settings setTelegram(@RequestBody TelegramSetting input, HttpServletRequest request) {
        ScreeningController.requireLoopback(request);
        if (input.enabled() == null || input.time() == null || !input.time().matches("([01][0-9]|2[0-3]):[0-5][0-9]")
                || input.preferences() == null || input.preferences().length() > 6000 || input.preferences().indexOf(0) >= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ange en giltig tid och högst 6 000 tecken jobbpreferenser.");
        }
        var updated = new TelegramSchedule.Settings(input.enabled(), LocalTime.parse(input.time()), input.preferences().strip());
        settings.saveTelegram(updated);
        return updated;
    }

    @GetMapping("/mail")
    AutomationSettings.Mail mail(HttpServletRequest request) {
        ScreeningController.requireLoopback(request);
        return settings.mail();
    }

    @PutMapping("/mail")
    AutomationSettings.Mail setMail(@RequestBody MailSetting input, HttpServletRequest request) {
        ScreeningController.requireLoopback(request);
        String cron = input.cron() == null ? "" : input.cron().strip();
        String folder = input.folder() == null ? "" : input.folder().strip();
        if (input.enabled() == null || cron.length() > 100 || !CronExpression.isValidExpression(cron)
                || folder.isEmpty() || folder.length() > 200 || folder.codePoints().anyMatch(Character::isISOControl)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ange ett giltigt schema och ett Outlook-mappnamn.");
        }
        var updated = new AutomationSettings.Mail(input.enabled(), cron, folder);
        settings.saveMail(updated);
        mailSync.configureSchedule();
        return updated;
    }

    record TelegramSetting(Boolean enabled, String time, String preferences) {}
    record MailSetting(Boolean enabled, String cron, String folder) {}
}
