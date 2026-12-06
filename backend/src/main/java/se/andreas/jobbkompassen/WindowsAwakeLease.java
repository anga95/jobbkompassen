package se.andreas.jobbkompassen;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class WindowsAwakeLease implements AutoCloseable {
    private final String id = UUID.randomUUID().toString().replace("-", "");
    private final SshCommand ssh;
    private final Process hold;
    private final Thread renewals;

    @FunctionalInterface
    interface SshCommand {
        Process start(String command) throws IOException;
    }

    private WindowsAwakeLease(SshCommand ssh, CompletableFuture<Boolean> acknowledged) throws IOException {
        this.ssh = ssh;
        this.hold = ssh.start("keep-awake " + id);
        this.renewals = Thread.startVirtualThread(() -> maintain(acknowledged));
    }

    static WindowsAwakeLease start(SshCommand ssh) throws IOException, InterruptedException {
        var acknowledged = new CompletableFuture<Boolean>();
        var lease = new WindowsAwakeLease(ssh, acknowledged);
        boolean confirmed = false;
        try {
            if (!acknowledged.get(25, TimeUnit.SECONDS)) {
                throw new IOException("Windows bekräftade inte spärren och dess första förnyelse");
            }
            confirmed = true;
            return lease;
        } catch (TimeoutException | ExecutionException failed) {
            throw new IOException("Windows kunde inte hållas vaket", failed);
        } finally {
            if (!confirmed) lease.close();
        }
    }

    void check() throws IOException {
        if (!renewals.isAlive() || !hold.isAlive()) {
            System.err.println("Windows-ai:s spärr mot strömsparläge försvann under körningen.");
            throw new IOException("Spärren mot strömsparläge avbröts");
        }
    }

    private void maintain(CompletableFuture<Boolean> acknowledged) {
        try (var input = hold.inputReader()) {
            if (!"AWAKE HELD".equals(input.readLine())) return;
            while (hold.isAlive()) {
                if (!renew()) {
                    System.err.println("Windows-ai kvitterade inte förnyelsen av spärren.");
                    return;
                }
                acknowledged.complete(true);
                Thread.sleep(Duration.ofSeconds(15));
            }
        } catch (IOException failed) {
            System.err.println("Windows-ai:s SSH-anslutning för spärren avbröts.");
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } finally {
            acknowledged.complete(false);
        }
    }

    private boolean renew() throws IOException, InterruptedException {
        if (signal("renew-awake")) return true;
        Thread.sleep(Duration.ofSeconds(2));
        return hold.isAlive() && signal("renew-awake");
    }

    private boolean signal(String command) throws IOException, InterruptedException {
        var process = ssh.start(command + " " + id);
        try {
            if (!process.waitFor(8, TimeUnit.SECONDS) || process.exitValue() != 0) return false;
            try (var output = process.getInputStream()) {
                return "AWAKE SIGNALLED".equals(new String(output.readNBytes(64), StandardCharsets.US_ASCII).strip());
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    @Override
    public void close() {
        renewals.interrupt();
        if (!hold.isAlive()) return;
        try {
            if (signal("release-awake") && hold.waitFor(8, TimeUnit.SECONDS) && hold.exitValue() == 0) {
                System.out.println("Windows-ai:s spärr mot strömsparläge har släppts.");
                return;
            }
            System.err.println("Windows-ai kvitterade inte att spärren släpptes.");
        } catch (IOException failed) {
            System.err.println("Windows-ai kunde inte nås för att släppa spärren.");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        hold.destroyForcibly();
    }
}
