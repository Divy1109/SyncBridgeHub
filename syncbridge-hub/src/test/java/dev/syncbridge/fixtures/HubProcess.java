package dev.syncbridge.fixtures;

import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * The hub as production runs it: the repackaged Boot jar of this build in its own JVM (FC-01), so a crash is a real
 * {@code SIGKILL} — no shutdown hooks, no lifecycle stop, open transactions rolled back by PostgreSQL, SQS messages left
 * in flight. Logs go to {@code target/hub-processes/<name>.log}.
 */
public final class HubProcess implements AutoCloseable {

    private final String name;
    private final Process process;
    private final Path log;

    private HubProcess(String name, Process process, Path log) {
        this.name = name;
        this.process = process;
        this.log = log;
    }

    /** Starts the jar with {@code args} and {@code env} added, and waits until Spring reports the context started. */
    public static HubProcess start(String name, List<String> args, Map<String, String> env) {
        Path jar = bootJar();
        Path log = Path.of("target", "hub-processes", name + ".log");
        try {
            Files.createDirectories(log.getParent());
            List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java")
                    .toString(), "-Xmx384m", "-XX:TieredStopAtLevel=1", "-jar", jar.toString()));
            command.addAll(args);
            ProcessBuilder pb = new ProcessBuilder(command).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.to(log.toFile()));
            pb.environment().putAll(env);
            HubProcess hub = new HubProcess(name, pb.start(), log);
            await("hub " + name + " started").atMost(Duration.ofSeconds(90)).pollInterval(Duration.ofMillis(200))
                    .until(() -> {
                        if (!hub.process.isAlive()) {
                            throw new IllegalStateException("hub " + name + " exited during start-up:\n" + hub.tail());
                        }
                        return hub.logText().contains("Started SyncBridgeApplication");
                    });
            return hub;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The outcome of a one-shot run: exit code and log. */
    public record Exit(int code, String log) {
    }

    /** Runs the jar with {@code args} and {@code env} added until it ends by itself (a one-shot such as migrate). */
    public static Exit runToExit(String name, List<String> args, Map<String, String> env, Duration atMost) {
        Path jar = bootJar();
        Path log = Path.of("target", "hub-processes", name + ".log");
        try {
            Files.createDirectories(log.getParent());
            List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java")
                    .toString(), "-Xmx384m", "-XX:TieredStopAtLevel=1", "-jar", jar.toString()));
            command.addAll(args);
            ProcessBuilder pb = new ProcessBuilder(command).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.to(log.toFile()));
            pb.environment().putAll(env);
            Process process = pb.start();
            if (!process.waitFor(atMost.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
                throw new IllegalStateException("hub " + name + " still running after " + atMost + ":\n"
                        + Files.readString(log));
            }
            return new Exit(process.exitValue(), Files.readString(log));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** {@code kill -9}: the JVM gets no chance to finish anything. */
    public void kill() {
        process.destroyForcibly();
        try {
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("hub " + name + " did not die");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** A thread dump of the running hub (virtual threads included), for failure diagnostics. */
    public String threadDump() {
        if (!process.isAlive()) {
            return "(hub " + name + " is not running)";
        }
        try {
            Path dump = log.resolveSibling(name + "-threads.txt").toAbsolutePath();
            Files.deleteIfExists(dump);
            // Thread.dump_to_file includes virtual threads, which run the hub's loops (Thread.print omits them)
            Process jcmd = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "jcmd").toString(),
                    Long.toString(process.pid()), "Thread.dump_to_file", "-format=text", dump.toString())
                    .redirectErrorStream(true).start();
            jcmd.getInputStream().readAllBytes();
            jcmd.waitFor(20, TimeUnit.SECONDS);
            return "(thread dump in " + dump + ")";
        } catch (IOException e) {
            return "(no thread dump: " + e + ")";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "(interrupted)";
        }
    }

    public String tail() {
        String text = logText();
        return text.length() <= 6_000 ? text : text.substring(text.length() - 6_000);
    }

    private String logText() {
        try {
            return Files.exists(log) ? Files.readString(log) : "";
        } catch (IOException e) {
            return "";
        }
    }

    @Override
    public void close() {
        if (process.isAlive()) {
            process.destroy();
            try {
                if (!process.waitFor(20, TimeUnit.SECONDS)) {
                    process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static Path bootJar() {
        try (Stream<Path> files = Files.list(Path.of("target"))) {
            return files.filter(p -> p.getFileName().toString().matches("syncbridge-hub-.*\\.jar"))
                    .filter(p -> !p.getFileName().toString().endsWith("-plain.jar")).findFirst()
                    .orElseThrow(() -> new IllegalStateException("no Boot jar in target/: run mvn package first"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
