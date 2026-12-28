package com.byteplugins.plasticlog.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.stream.Stream;

/** The read-only questions the Log and the file history ask about one repository ("name@server"). Checked-in data never changes, so it is kept on disk. */
public final class Repository {
    /** File history is shown in portions, so that its newest part appears at once. */
    private static final int PORTION = 8;
    private static final String DATE = "yyyy-MM-ddTHH:mm:sszzz";

    public final String name;
    private final Cm cm;
    private final Path cache;

    /** {@code cache}: a folder for this repository alone. */
    public Repository(Cm cm, String name, Path cache) throws CmException {
        this.cm = cm;
        this.name = name;
        this.cache = cache;
        try {
            Files.createDirectories(cache.resolve("changes"));
            Files.createDirectories(cache.resolve("content"));
        } catch (IOException e) {
            throw new CmException("Cannot create the cache folder " + cache, e);
        }
    }

    /** {@code before}: an earlier snapshot of the same repository, or null; its merge links are not fetched again. */
    public Snapshot load(Snapshot before, Runnable checkCanceled) throws CmException {
        int known = before == null || before.changesets.isEmpty() ? -1 : before.changesets.stream().mapToInt(Changeset::id).max().orElse(-1);
        List<Callable<List<Map<String, String>>>> questions = List.of(
                () -> find("changeset", null),
                () -> find("merge", known < 0 ? null : "dstchangeset > " + known),
                () -> find("branch", null),
                () -> find("label", null));
        List<List<Map<String, String>>> a = together(questions, checkCanceled);
        Map<String, Integer> branches = Snapshot.refs(a.get(2));
        List<Changeset> changesets = changesets(a.get(0));
        Set<Integer> ids = new HashSet<>();
        for (Changeset c : changesets) ids.add(c.id());
        // A check-in between the questions: the branch list is already newer than the changesets.
        if (!ids.containsAll(branches.values())) changesets = changesets(together(List.of(questions.getFirst()), checkCanceled).getFirst());

        List<Snapshot.Merge> merges = new ArrayList<>(before == null ? List.of() : before.merges);
        for (Map<String, String> m : a.get(1)) merges.add(new Snapshot.Merge(Snapshot.number(m.get("SRCCHANGESET")), Snapshot.number(m.get("DSTCHANGESET")), !"merge".equals(m.get("TYPE")), m.getOrDefault("TYPE", "").contains("subtractive")));
        return new Snapshot(changesets, merges, branches, Snapshot.refs(a.get(3)));
    }

    private List<Map<String, String>> find(String type, String where) throws CmException {
        String query = (where == null ? "" : "where " + where + " ") + "on repository '" + name + "'";
        return Records.parse(cm.text(Repository::checkInterrupted, "find", type, query, "--xml", "--encoding=utf-8", "--dateformat=" + DATE));
    }

    static List<Changeset> changesets(List<Map<String, String>> records) throws CmException {
        List<Changeset> out = new ArrayList<>(records.size());
        for (Map<String, String> r : records) {
            int id = Snapshot.number(r.get("CHANGESETID"));
            String guid = r.getOrDefault("GUID", "").strip();
            try {
                if (id < 0 || id >= Changeset.MAX_ID || UUID.fromString(guid).toString().length() != guid.length()) throw new IllegalArgumentException("changeset " + id + ", guid " + guid);
                out.add(new Changeset(id, guid.toLowerCase(java.util.Locale.ROOT), Snapshot.number(r.get("PARENT")), r.getOrDefault("BRANCH", ""), r.getOrDefault("OWNER", ""),
                        OffsetDateTime.parse(r.getOrDefault("DATE", "")).toInstant().toEpochMilli(), r.getOrDefault("COMMENT", "")));
            } catch (IllegalArgumentException | DateTimeParseException e) {
                throw new CmException("Unexpected changeset in the answer of cm find: " + e.getMessage(), e);
            }
        }
        return out;
    }

    public String user(Runnable checkCanceled) throws CmException {
        return cm.text(checkCanceled, "whoami").strip();
    }

    /** The files a changeset changed against its parent. */
    public List<FileChange> changes(Changeset c, Runnable checkCanceled) throws CmException {
        // Nothing to compare the first changeset with; it only holds the empty root folder.
        if (c.parent() < 0) return List.of();
        Path file = cache.resolve("changes").resolve(c.hash());
        byte[] known = cached(file);
        if (known != null) return FileChange.parse(new String(known, StandardCharsets.UTF_8), c.parent());
        byte[] answer = diff(checkCanceled, "cs:" + c.id() + "@" + name);
        List<FileChange> changes = FileChange.parse(new String(answer, StandardCharsets.UTF_8), c.parent());
        store(file, answer);
        return changes;
    }

    private byte[] diff(Runnable checkCanceled, String... specs) throws CmException {
        List<String> args = new ArrayList<>(List.of("diff"));
        args.addAll(List.of(specs));
        args.addAll(List.of("--repositorypaths", "--encoding=utf-8", "--format=" + FileChange.FORMAT));
        return cm.run(checkCanceled, args.toArray(String[]::new));
    }

    /** In a spec cm takes everything after an @ for the repository, so "Model@Run.fbx" has to be named by its number. */
    private String item(String path, int changeset, Runnable checkCanceled) throws CmException {
        return path.indexOf('@') < 0 ? content(path, changeset) : "rev:itemid:" + numbers(path, changeset, checkCanceled)[0] + "#cs:" + changeset;
    }

    /** The item and revision number of a path in a changeset. */
    private String[] numbers(String path, int changeset, Runnable checkCanceled) throws CmException {
        // A folder comes before its content.
        String first = cm.text(checkCanceled, "ls", path, "--tree=" + changeset + "@" + name, "--format={itemid}|{revid}").lines().findFirst().orElse("");
        String[] numbers = first.strip().split("\\|");
        if (numbers.length != 2 || Snapshot.number(numbers[0]) < 0 || Snapshot.number(numbers[1]) < 0) throw new CmException(path + " does not exist in changeset " + changeset);
        return numbers;
    }

    /** {@code spec}: from a {@link FileChange} or {@link #content(String, int)}. */
    public byte[] content(String spec, Runnable checkCanceled) throws CmException {
        Path file = cache.resolve("content").resolve(UUID.nameUUIDFromBytes(spec.getBytes(StandardCharsets.UTF_8)).toString());
        byte[] known = cached(file);
        if (known != null) return known;
        Path part = null;
        try {
            part = Files.createTempFile(cache, "part", null);
            // Not through the standard output: cm converts line ends there, which damages binary files.
            int at = spec.lastIndexOf("#cs:");
            String exact = spec.startsWith("serverpath:") && spec.indexOf('@') >= 0 ? "revid:" + numbers(spec.substring("serverpath:".length(), at), Integer.parseInt(spec.substring(at + 4)), checkCanceled)[1] : spec;
            cm.run(checkCanceled, "cat", exact + "@" + name, "--file=" + part);
            byte[] b = Files.readAllBytes(part);
            keep(part, file);
            return b;
        } catch (IOException e) {
            throw new CmException("Cannot store " + spec, e);
        } finally {
            try {
                if (part != null) Files.deleteIfExists(part);
            } catch (IOException e) {
                // Left for the next clean-up of the cache.
            }
        }
    }

    /** The changesets that touched a file or anything in a folder; {@code path} as it is called in {@code at}. Merges that only took a file over are left out, as in git. */
    public Set<Integer> touching(Snapshot s, String path, boolean directory, int at, Runnable checkCanceled) throws CmException {
        if (directory) return history(path, at, checkCanceled);
        String folder = path.substring(0, Math.max(1, path.lastIndexOf('/')));
        List<Set<Integer>> both = together(List.of(() -> history(path, at, Repository::checkInterrupted), () -> history(folder, at, Repository::checkInterrupted)), checkCanceled);
        Set<Integer> ids = both.getFirst();
        ids.addAll(s.cherryPicks(ids, both.getLast()));
        return ids;
    }

    private Set<Integer> history(String path, int at, Runnable checkCanceled) throws CmException {
        return revisions(path, at, checkCanceled).changesets();
    }

    /** {@code revisions}: numbers of an item's revisions. {@code moved}: whether it was ever moved or deleted, on any branch. */
    private record History(Set<String> revisions, Set<Integer> changesets, boolean moved) {}

    private History revisions(String path, int at, Runnable checkCanceled) throws CmException {
        Set<String> revisions = new HashSet<>();
        Set<Integer> changesets = new HashSet<>();
        boolean moved = false;
        String answer = cm.text(checkCanceled, "history", item(path, at, checkCanceled) + "@" + name, "--moveddeleted", "--format={id}|{changesetid}|{itemid}");
        for (String line : answer.split("\\R")) {
            String[] f = line.split("\\|", -1);
            if (f.length != 3 || Snapshot.number(f[1]) < 0) continue;
            revisions.add(f[0]);
            changesets.add(Snapshot.number(f[1]));
            // Only moves and deletions come without an item.
            moved |= f[2].isBlank();
        }
        return new History(revisions, changesets, moved);
    }

    /** The spec of a file as it was in a changeset, for {@link #content(String, Runnable)}. */
    public static String content(String path, int changeset) {
        return "serverpath:" + path + "#cs:" + changeset;
    }

    /** {@code path}: what the file was called after the changeset; before it, when the changeset deleted the file. */
    public record FileRevision(Changeset changeset, String path, boolean deleted) {}

    /**
     * The history of one file, newest first, as {@code path} in changeset {@code at} and through its earlier names.
     * {@code inside}: the changesets that may appear.
     */
    public void fileHistory(Snapshot s, String path, int at, Set<Integer> inside, Runnable checkCanceled, Consumer<FileRevision> out) throws CmException {
        Changeset last = s.get(at);
        // cm knows nothing about a path in the changeset that deleted it.
        if (last != null && last.parent() >= 0 && changes(last, checkCanceled).stream().anyMatch(f -> f.newPath() == null && path.equals(f.oldPath()))) at = last.parent();
        int start = at;
        List<Callable<History>> histories = new ArrayList<>(List.of(() -> revisions(path, start, Repository::checkInterrupted)));
        for (int i = path.lastIndexOf('/'); i > 0; i = path.lastIndexOf('/', i - 1)) {
            String above = path.substring(0, i);
            histories.add(() -> revisions(above, start, Repository::checkInterrupted));
        }
        // Cherry-picks are looked up through the folder; for a file at the top that is the root itself.
        if (histories.size() == 1) histories.add(() -> revisions("/", start, Repository::checkInterrupted));
        List<History> found = together(histories, checkCanceled);
        Set<Integer> ids = new HashSet<>(found.getFirst().changesets);
        ids.addAll(s.cherryPicks(ids, found.get(1).changesets));
        boolean moved = found.stream().anyMatch(History::moved);
        Set<String> specs = new HashSet<>();
        for (String id : found.getFirst().revisions) specs.add("revid:" + id);
        List<Changeset> touching = s.changesets.stream().filter(c -> ids.contains(c.id()) && inside.contains(c.id())).toList();
        // Without a move the name never changed; finding it out takes a command for every changeset.
        if (!moved) {
            for (Changeset c : touching) out.accept(new FileRevision(c, path, false));
            return;
        }
        String name = path;
        for (int i = 0; i < touching.size(); i += PORTION) {
            List<Changeset> portion = touching.subList(i, Math.min(touching.size(), i + PORTION));
            List<Callable<List<FileChange>>> diffs = new ArrayList<>();
            for (Changeset c : portion) diffs.add(() -> changes(c, Repository::checkInterrupted));
            List<List<FileChange>> changes = together(diffs, checkCanceled);
            for (int k = 0; k < portion.size(); k++) {
                FileChange f = find(changes.get(k), specs, name);
                boolean deleted = f != null && f.newPath() == null;
                if (f != null) name = deleted ? f.oldPath() : f.newPath();
                out.accept(new FileRevision(portion.get(k), name, deleted));
                if (f != null && f.oldPath() != null) name = f.oldPath();
            }
        }
    }

    /** A revision number says for sure which file it is; branches may know the same file by different names. */
    private static FileChange find(List<FileChange> changes, Set<String> specs, String name) {
        for (FileChange f : changes) if (!f.directory() && f.newSpec() != null && specs.contains(f.newSpec())) return f;
        for (FileChange f : changes) if (!f.directory() && f.oldSpec() != null && specs.contains(f.oldSpec())) return f;
        for (FileChange f : changes) if (!f.directory() && name.equals(f.newPath() == null ? f.oldPath() : f.newPath())) return f;
        return null;
    }

    /** What changed from one changeset to another, whatever lies between them. */
    public List<FileChange> between(int from, int to, Runnable checkCanceled) throws CmException {
        if (from == to) return List.of();
        return FileChange.parse(new String(diff(checkCanceled, "cs:" + from + "@" + name, "cs:" + to + "@" + name), StandardCharsets.UTF_8), from);
    }

    /** Deletes the least recently used files until the cache is below {@code limit} bytes. */
    public void trim(long limit) {
        record Entry(Path path, long size, FileTime used) {}
        List<Entry> entries = new ArrayList<>();
        try (Stream<Path> files = Files.walk(cache)) {
            for (Path p : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) entries.add(new Entry(p, Files.size(p), Files.getLastModifiedTime(p)));
            long size = entries.stream().mapToLong(Entry::size).sum();
            entries.sort(Comparator.comparing(Entry::used));
            for (Entry e : entries) {
                if (size <= limit) break;
                Files.deleteIfExists(e.path);
                size -= e.size;
            }
        } catch (IOException | java.io.UncheckedIOException e) {
            // Trimming is retried the next time the project opens.
        }
    }

    private static byte[] cached(Path file) {
        try {
            byte[] b = Files.readAllBytes(file);
            Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis()));
            return b;
        } catch (IOException e) {
            return null;
        }
    }

    private void store(Path file, byte[] content) {
        try {
            Path part = Files.createTempFile(cache, "part", null);
            Files.write(part, content);
            keep(part, file);
        } catch (IOException e) {
            // It is only a cache.
        }
    }

    /** Two threads may bring the same content at the same time; either copy will do. */
    private static void keep(Path part, Path file) throws IOException {
        try {
            Files.move(part, file, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.deleteIfExists(part);
        }
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    /** Runs the tasks at the same time; {@code checkCanceled} runs on the calling thread, the only one that knows its caller. */
    public static <T> List<T> together(List<? extends Callable<T>> tasks, Runnable checkCanceled) throws CmException {
        List<FutureTask<T>> running = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        for (Callable<T> t : tasks) {
            FutureTask<T> f = new FutureTask<>(t);
            running.add(f);
            threads.add(Thread.ofVirtual().start(f));
        }
        try {
            List<T> out = new ArrayList<>();
            for (FutureTask<T> f : running) {
                while (true) {
                    try {
                        out.add(f.get(50, TimeUnit.MILLISECONDS));
                        break;
                    } catch (TimeoutException e) {
                        checkCanceled.run();
                    }
                }
            }
            return out;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CmException("interrupted", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof CmException c) throw c;
            throw new CmException(String.valueOf(e.getCause()), e.getCause());
        } finally {
            threads.forEach(Thread::interrupt);
        }
    }
}
