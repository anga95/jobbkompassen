package se.andreas.jobbkompassen;

import java.io.IOException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WindowsAwakeLeaseTest {
    @Test
    void renewsAndReleasesTheSameWindowsLeaseThroughSeparateCommands() throws Exception {
        var commands = new CopyOnWriteArrayList<String>();
        var hold = new AtomicReference<Process>();
        try (var lease = WindowsAwakeLease.start(command -> {
            commands.add(command);
            if (command.startsWith("keep-awake ")) {
                var process = process("printf 'AWAKE HELD\\r\\n'; cat >/dev/null");
                hold.set(process);
                return process;
            }
            if (command.startsWith("release-awake ")) hold.get().getOutputStream().close();
            return process("printf 'AWAKE SIGNALLED\\r\\n'");
        })) {
            lease.check();
        }

        String id = commands.getFirst().split(" ")[1];
        assertThat(id).matches("[a-f0-9]{32}");
        assertThat(commands).containsExactly("keep-awake " + id, "renew-awake " + id, "release-awake " + id);
        assertThat(hold.get().isAlive()).isFalse();
    }

    @Test
    void refusesToRankWhenRenewalIsNotAcknowledgedAndReleasesTheLease() throws Exception {
        var hold = process("printf 'AWAKE HELD\\n'; cat >/dev/null");
        assertThatThrownBy(() -> WindowsAwakeLease.start(command -> {
            if (command.startsWith("keep-awake ")) return hold;
            if (command.startsWith("renew-awake ")) return process("exit 1");
            hold.getOutputStream().close();
            return process("printf 'AWAKE SIGNALLED\\n'");
        })).isInstanceOf(IOException.class);
        assertThat(hold.isAlive()).isFalse();
    }

    private static Process process(String script) throws IOException {
        return new ProcessBuilder("sh", "-c", script).start();
    }
}
