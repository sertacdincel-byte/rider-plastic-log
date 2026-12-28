package com.byteplugins.plasticlog.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs cm. Commands that only read must run outside the workspace: inside one, cm takes the workspace lock
 * and other Plastic operations fail with "The workspace is busy".
 */
public final class Cm {
    private static final Set<String> READ_ONLY = Set.of("find", "diff", "cat", "history", "ls", "whoami");
    private static final Set<String> WRITING = Set.of("add", "checkin", "status", "switch", "ls", "diff", "undo");
    private static final Set<String> WRITING_PAIRS = Set.of("branch create", "label create", "shelveset create", "shelveset delete");
    private static final Pattern RESULT = Pattern.compile("(?s)(.*?)CommandResult (-?\\d+)\\s*");
    private static final long TIMEOUT_NANOS = TimeUnit.MINUTES.toNanos(3);

    private final Semaphore slots = new Semaphore(4);
    private final String exe;
    private final Path dir;

    /** {@code dir}: an existing folder outside every workspace. */
    public Cm(String exe, Path dir) {
        this.exe = exe;
        this.dir = dir;
    }

    public static String locate() {
        List<Path> places = new ArrayList<>();
        boolean windows = System.getProperty("os.name", "").startsWith("Windows");
        String name = windows ? "cm.exe" : "cm";
        String path = System.getenv("PATH");
        if (path != null) {
            for (String p : path.split(java.io.File.pathSeparator)) {
                try {
                    if (!p.isBlank()) places.add(Path.of(p.replace("\"", ""), name));
                } catch (java.nio.file.InvalidPathException e) {
                    // A broken PATH entry is not ours to report.
                }
            }
        }
        if (windows) places.add(Path.of("C:\\Program Files\\PlasticSCM5\\client\\cm.exe"));
        else places.add(Path.of("/usr/local/bin/cm"));
        for (Path p : places) if (Files.isRegularFile(p)) return p.toString();
        return name;
    }

    public String text(Runnable checkCanceled, String... args) throws CmException {
        return new String(run(checkCanceled, args), StandardCharsets.UTF_8);
    }

    /** {@code checkCanceled} is called while waiting and stops the command by throwing. */
    public byte[] run(Runnable checkCanceled, String... args) throws CmException {
        if (!READ_ONLY.contains(args[0])) throw new IllegalArgumentException("not a read-only command: " + args[0]);
        try {
            while (!slots.tryAcquire(50, TimeUnit.MILLISECONDS)) checkCanceled.run();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CmException("interrupted", e);
        }
        try {
            return start(dir, checkCanceled, TIMEOUT_NANOS, null, line -> {}, args);
        } finally {
            slots.release();
        }
    }

    /**
     * Runs a command that works on a workspace or changes the repository; it is never cancelled halfway.
     * It goes through "cm shell": a command line is too short for many paths, and read from the standard input
     * by the command itself they lose every character outside the console's code page.
     */
    public String write(List<String> args) throws CmException {
        return write(args, line -> {});
    }

    /** {@code progress} gets some of the lines cm prints, as they come. */
    public String write(List<String> args, Consumer<String> progress) throws CmException {
        boolean pair = args.size() > 1 && WRITING_PAIRS.contains(args.get(0) + " " + args.get(1));
        boolean update = args.getFirst().equals("update") && args.contains("--dontmerge") && args.contains("--noinput");
        if (!pair && !update && !WRITING.contains(args.getFirst())) throw new IllegalArgumentException("not a writing command: " + args.getFirst());
        Answer a = shell(dir, args, progress);
        if (a.code != 0) {
            String said = a.text.lines().filter(l -> !l.isBlank() && !l.startsWith("CI_START") && !l.startsWith("STAGE") && !l.startsWith("Performing switch") && !l.startsWith("Setting the new selector")).limit(10).reduce((x, y) -> x + "\n" + y).orElse("");
            throw new CmException(said.isEmpty() ? "cm " + args.getFirst() + " failed" : said);
        }
        return a.text;
    }

    /** What cm printed, whether it calls that a success or not. */
    record Answer(int code, String text) {}

    /** Merging takes its workspace from the folder it runs in, and calls it a failure when conflicts are left. */
    Answer inside(Path workspace, List<String> args, Consumer<String> progress) throws CmException {
        if (!args.getFirst().equals("merge") || args.stream().anyMatch(a -> a.startsWith("--to") || a.startsWith("--destination"))) throw new IllegalArgumentException("not a merge into a workspace: " + args);
        return shell(workspace, args, progress);
    }

    private Answer shell(Path folder, List<String> args, Consumer<String> progress) throws CmException {
        StringBuilder line = new StringBuilder();
        for (String a : args) {
            if (a.indexOf('"') >= 0 || a.indexOf('\n') >= 0 || a.indexOf('\r') >= 0) throw new CmException("Cannot pass this to cm: " + a);
            line.append(line.isEmpty() ? "" : " ").append('"').append(a).append('"');
        }
        String output = new String(start(folder, () -> {}, Long.MAX_VALUE, line.append('\n').toString().getBytes(StandardCharsets.UTF_8), progress, "shell", "--encoding=UTF-8"), StandardCharsets.UTF_8);
        Matcher m = RESULT.matcher(output);
        if (!m.matches()) throw new CmException("cm " + args.getFirst() + " ended without a result; look at the Log and the local changes before trying again.\n" + output.strip());
        return new Answer(Integer.parseInt(m.group(2)), m.group(1));
    }

    private byte[] start(Path folder, Runnable checkCanceled, long timeout, byte[] input, Consumer<String> progress, String... args) throws CmException {
        List<String> command = new ArrayList<>(List.of(args));
        command.addFirst(exe);
        Process p;
        try {
            p = new ProcessBuilder(command).directory(folder.toFile()).start();
        } catch (IOException e) {
            throw new CmException("Cannot run " + exe + ". Is the Unity Version Control client installed?", e);
        }
        try {
            CompletableFuture<byte[]> out = drain(p.getInputStream(), progress), err = drain(p.getErrorStream(), line -> {});
            try (OutputStream in = p.getOutputStream()) {
                if (input != null) in.write(input);
            } catch (IOException e) {
                // It ended before reading everything; its exit code and output say why.
            }
            long start = System.nanoTime();
            while (!p.waitFor(50, TimeUnit.MILLISECONDS)) {
                checkCanceled.run();
                if (System.nanoTime() - start > timeout) throw new CmException("cm " + args[0] + " did not answer within 3 minutes");
            }
            byte[] o = out.join();
            if (p.exitValue() != 0) {
                String said = (new String(err.join(), StandardCharsets.UTF_8) + "\n" + new String(o, StandardCharsets.UTF_8)).strip();
                throw new CmException(said.isEmpty() ? "cm " + args[0] + " failed with exit code " + p.exitValue() : said.lines().limit(5).reduce((a, b) -> a + "\n" + b).orElse(said));
            }
            return o;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CmException("interrupted", e);
        } catch (java.util.concurrent.CompletionException e) {
            throw new CmException("cannot read the output of cm " + args[0], e);
        } finally {
            if (p.isAlive()) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
            }
        }
    }

    private static CompletableFuture<byte[]> drain(InputStream in, Consumer<String> progress) {
        CompletableFuture<byte[]> f = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try (in) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] part = new byte[8192];
                for (int n; (n = in.read(part)) > 0; ) {
                    b.write(part, 0, n);
                    new String(part, 0, n, StandardCharsets.UTF_8).lines().filter(l -> !l.isBlank()).reduce((x, y) -> y).ifPresent(progress);
                }
                f.complete(b.toByteArray());
            } catch (IOException e) {
                f.completeExceptionally(new UncheckedIOException(e));
            }
        });
        return f;
    }
}
