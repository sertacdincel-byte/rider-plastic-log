package com.byteplugins.plasticlog.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Local changes kept on the server without checking them in. */
public final class Shelves {
    public record Shelve(int id, String date, String comment) {}

    private static final Pattern CREATED = Pattern.compile("(?m)^sh:(\\d+)@");

    private Shelves() {}

    /** The user's own, newest first. */
    public static List<Shelve> list(Cm cm, String repository, Runnable checkCanceled) throws CmException {
        List<Shelve> out = new ArrayList<>();
        for (Map<String, String> r : Records.parse(cm.text(checkCanceled, "find", "shelve", "where owner = 'me' on repository '" + repository + "'", "--xml", "--encoding=utf-8", "--dateformat=yyyy-MM-dd HH:mm")))
            out.add(new Shelve(Snapshot.number(r.get("SHELVEID")), r.getOrDefault("DATE", ""), r.getOrDefault("COMMENT", "").strip()));
        out.removeIf(s -> s.id < 0);
        out.sort(java.util.Comparator.comparingInt(Shelve::id).reversed());
        return out;
    }

    /** Through the shell: for shelves cm diff ignores its own option for the encoding. */
    private static List<FileChange> changes(Cm cm, String repository, int id) throws CmException {
        return FileChange.parse(cm.write(List.of("diff", "sh:" + id + "@" + repository, "--repositorypaths", "--format=" + FileChange.FORMAT)), 0);
    }

    /**
     * Keeps the chosen changes on the server and takes them out of the workspace, but only once the server names every one of them.
     * {@code others}: the paths of the pending changes that were not chosen. Returns the number of the shelve.
     */
    public static int create(Cm cm, Path root, String repository, List<Checkin.Item> chosen, Collection<String> others, String comment) throws CmException {
        List<String> paths = Checkin.paths(chosen, others);
        List<String> args = new ArrayList<>(List.of("shelveset", "create"));
        args.addAll(paths);
        args.addAll(List.of("--all", "--summaryformat"));
        Path message = null;
        String said;
        try {
            message = Files.createTempFile("plasticlog", ".txt");
            Files.writeString(message, comment, StandardCharsets.UTF_8);
            args.add("--commentsfile=" + message);
            said = cm.write(args);
        } catch (IOException e) {
            throw new CmException("Cannot write the comment of the shelve", e);
        } finally {
            try {
                if (message != null) Files.deleteIfExists(message);
            } catch (IOException e) {
                // A temporary file; the system removes it.
            }
        }
        Matcher m = CREATED.matcher(said);
        if (!m.find()) throw new CmException("cm did not say which shelve it made; the local changes were left alone.\n" + said.strip());
        int id = Integer.parseInt(m.group(1));
        String base = Branches.spell(root);
        Set<String> kept = new HashSet<>();
        for (FileChange c : changes(cm, repository, id)) {
            if (c.newPath() != null) kept.add(Merges.key(c.newPath()));
            if (c.oldPath() != null) kept.add(Merges.key(c.oldPath()));
        }
        // A folder is not listed when something in it is.
        List<String> missing = chosen.stream().filter(i -> !i.directory()).map(i -> server(base, i.path())).filter(p -> !kept.contains(Merges.key(p)) && kept.stream().noneMatch(k -> k.startsWith(Merges.key(p) + "/"))).toList();
        if (!missing.isEmpty()) throw new CmException("Shelve " + id + " was made, but it lacks " + String.join(", ", missing.subList(0, Math.min(5, missing.size()))) + ". The local changes were left alone.");

        List<Path> added = new ArrayList<>();
        for (Branches.Pending p : Branches.pending(cm, root))
            if (p.kind().contains("AD") && !p.directory() && chosen.stream().anyMatch(i -> Merges.key(server(base, i.path())).equals(Merges.key(p.path())))) added.add(root.resolve(p.path().substring(1)));
        // Undoing an added file leaves it behind; only what the server gives back byte by byte may go.
        List<Path> safe = new ArrayList<>();
        for (Path p : added) if (same(cm, repository, id, base, p)) safe.add(p);
        List<String> undo = new ArrayList<>(List.of("undo"));
        undo.addAll(new LinkedHashSet<>(paths));
        try {
            cm.write(undo);
            for (Path p : safe) Files.deleteIfExists(p);
        } catch (CmException | IOException e) {
            throw new CmException("The changes are in shelve " + id + ", but they could not be taken out of the workspace: " + e.getMessage(), e);
        }
        return id;
    }

    private static boolean same(Cm cm, String repository, int id, String base, Path file) throws CmException {
        String path = server(base, file.toString());
        if (path.indexOf('@') >= 0) return false;
        Path part = null;
        try {
            part = Files.createTempFile("plasticlog", null);
            cm.run(() -> {}, "cat", "serverpath:" + path + "#sh:" + id + "@" + repository, "--file=" + part);
            return Arrays.equals(Files.readAllBytes(part), Files.readAllBytes(file));
        } catch (IOException e) {
            return false;
        } finally {
            try {
                if (part != null) Files.deleteIfExists(part);
            } catch (IOException e) {
                // A temporary file; the system removes it.
            }
        }
    }

    private static String server(String base, String path) {
        return path.replace('\\', '/').substring(base.length());
    }

    public static void delete(Cm cm, String repository, int id) throws CmException {
        cm.write(List.of("shelveset", "delete", "sh:" + id + "@" + repository));
    }
}
