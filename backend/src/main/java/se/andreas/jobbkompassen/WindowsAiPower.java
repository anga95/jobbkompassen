package se.andreas.jobbkompassen;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;

final class WindowsAiPower implements AutoCloseable {
    private final String target;
    private final Path sshDirectory;
    private final String broadcast;
    private final byte[] mac;
    private long ownedResume;
    private WindowsAwakeLease awake;

    WindowsAiPower(String target, Path sshDirectory, String broadcast, String mac) {
        if (!target.matches("[a-zA-Z0-9_.-]+@[a-zA-Z0-9][a-zA-Z0-9.-]*")) {
            throw new IllegalArgumentException("Ogiltigt SSH-mål för Windows");
        }
        this.target = target;
        this.sshDirectory = sshDirectory;
        this.broadcast = broadcast;
        this.mac = HexFormat.of().parseHex(mac.replace(":", "").replace("-", ""));
        if (this.mac.length != 6) throw new IllegalArgumentException("Ogiltig MAC-adress");
    }

    boolean wakeIfNeeded() throws IOException, InterruptedException {
        ownedResume = 0;
        if (status() != null) {
            System.out.println("Windows-ai var redan igång.");
            return false;
        }

        Instant wakeRequested = Instant.now();
        byte[] packet = new byte[102];
        Arrays.fill(packet, 0, 6, (byte) 0xff);
        for (int i = 0; i < 16; i++) {
            System.arraycopy(mac, 0, packet, 6 + i * mac.length, mac.length);
        }
        try (var socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            socket.send(new DatagramPacket(packet, packet.length, InetAddress.getByName(broadcast), 9));
        }
        System.out.printf("Wake-on-LAN skickat till Windows-ai. NAS-tid: %s.%n", wakeRequested);

        long until = System.nanoTime() + Duration.ofMinutes(2).toNanos();
        Long lastResume = null;
        while (System.nanoTime() < until) {
            Long resume = status();
            if (resume != null) {
                if (lastResume == null) {
                    // Give Windows time to publish the event after SSH starts responding.
                    until = Math.min(until, System.nanoTime() + Duration.ofSeconds(20).toNanos());
                }
                lastResume = resume;
                if (resumeFollowedWake(resume, wakeRequested, Instant.now())) {
                    ownedResume = resume;
                    System.out.println("Windows-ai rapporterar en nätverksväckning efter paketet.");
                    return true;
                }
            }
            Thread.sleep(2000);
        }
        if (lastResume != null) {
            System.out.printf("Windows senaste nätverksväckning: %s. NAS-tid: %s.%n",
                    lastResume == 0 ? "saknas" : Instant.ofEpochMilli(lastResume), Instant.now());
            System.out.println("Ingen matchande nätverksväckning registrerad. Windows lämnas igång.");
            return true;
        }
        System.err.println("Windows-ai svarade inte på SSH-status efter Wake-on-LAN.");
        throw new IOException("Windows svarade inte efter Wake-on-LAN");
    }

    static boolean resumeFollowedWake(long resume, Instant wakeRequested, Instant now) {
        // Only an Ethernet resume between the packet and the status response is eligible.
        return resume > wakeRequested.toEpochMilli() && resume <= now.toEpochMilli();
    }

    private Long status() throws IOException, InterruptedException {
        String result = ssh("status");
        if (result == null) return null;
        if (!result.matches("(RESUME [0-9]{1,13}|BOOT [0-9]{1,12})")) throw new IOException("Ogiltigt Windows-statussvar");
        return result.startsWith("RESUME ") ? Long.parseLong(result.substring(7)) : 0L;
    }

    private String ssh(String command) throws IOException, InterruptedException {
        var process = sshProcess(command);
        try {
            if (!process.waitFor(10, TimeUnit.SECONDS)) return null;
            if (process.exitValue() != 0) return null;
            try (var output = process.getInputStream()) {
                return new String(output.readNBytes(128), java.nio.charset.StandardCharsets.UTF_8).strip();
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private Process sshProcess(String command) throws IOException {
        return new ProcessBuilder("ssh", "-F", "/dev/null", "-T", "-i", sshDirectory.resolve("id_ed25519").toString(),
                "-o", "BatchMode=yes", "-o", "IdentitiesOnly=yes", "-o", "ConnectTimeout=4",
                "-o", "StrictHostKeyChecking=yes", "-o", "HostKeyAlgorithms=ssh-ed25519",
                "-o", "GlobalKnownHostsFile=/dev/null",
                "-o", "UserKnownHostsFile=" + sshDirectory.resolve("known_hosts"), target, command)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
    }

    void keepAwake() throws IOException, InterruptedException {
        try {
            awake = WindowsAwakeLease.start(this::sshProcess);
            System.out.println("Windows-ai hålls vaket under Strata-körningen.");
        } catch (IOException failed) {
            System.err.println("Windows-ai kunde inte bekräfta spärren mot strömsparläge.");
            throw failed;
        }
    }

    void checkAwake() throws IOException {
        if (awake != null) awake.check();
    }

    @Override
    public void close() {
        boolean interrupted = Thread.interrupted();
        try {
            if (awake != null) {
                awake.close();
                awake = null;
            }
            if (ownedResume == 0) return;
            long resume = ownedResume;
            ownedResume = 0;
            if ("SLEEP ACCEPTED".equals(ssh("sleep " + resume))) {
                System.out.println("Windows-ai accepterade strömsparläge.");
            } else {
                System.err.println("Windows bekräftade inte strömsparläget via SSH.");
            }
        } catch (IOException failed) {
            System.err.println("Windows kunde inte nås för strömsparläge.");
        } catch (InterruptedException stopped) {
            interrupted = true;
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
