package se.andreas.jobbkompassen;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
public class JobbkompassenApplication {
    public static void main(String[] args) {
        if (args.length > 0 && args[0].startsWith("--telegram-")) {
            int exitCode = TelegramWatch.run(args);
            if (exitCode != 0) System.exit(exitCode);
            return;
        }
        SpringApplication.run(JobbkompassenApplication.class, args);
    }
}
