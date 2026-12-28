package com.byteplugins.plasticlog.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/** Creates branches and switches a workspace to one. */
public final class Branches {
    /** {@code kind}: cm's code, such as CH or AD+CO. Paths are server paths; {@code oldPath} is null unless the item was moved. {@code merged}: it came with a merge that is not checked in. */
    public record Pending(String kind, String path, String oldPath, boolean directory, boolean merged) {
        public Pending(String kind, String path, String oldPath, boolean directory) {
            this(kind, path, oldPath, directory, false);
        }

        /** cm carries an edited file over to another branch, and a file it does not control simply stays. */
        private boolean carried() {
            return isPrivate() || kind.equals("CH") && !directory;
        }

        private boolean isPrivate() {
            return kind.equals("PR");
        }

        String word() {
            if (kind.contains("AD") || kind.contains("CP")) return "added";
            if (kind.contains("MV") || kind.contains("LM")) return "moved";
            if (kind.contains("DE") || kind.contains("LD")) return "deleted";
            return kind.contains("CO") ? "checked out" : "changed";
        }
    }

    private Branches() {}

    /** What is wrong with the last part of a new branch's name, or null. */
    public static String problem(String name) {
        if (name.isBlank()) return "Enter a name";
        if (!name.equals(name.strip())) return "The name cannot start or end with a space";
        for (char c : name.toCharArray()) if ("@#/:\"?'*".indexOf(c) >= 0 || c < ' ') return "The name cannot contain " + (c < ' ' ? "control characters" : c);
        return null;
    }

    /** The new branch starts at changeset {@code base}, wherever that is; {@code parent} only gives it its place in the tree. */
    public static String create(Cm cm, String repository, String parent, String name, int base) throws CmException {
        String problem = problem(name);
        if (problem != null) throw new CmException(problem);
        String branch = parent + "/" + name;
        cm.write(List.of("branch", "create", "br:" + branch + "@" + repository, "--changeset=cs:" + base + "@" + repository));
        return branch;
    }

    public static List<Pending> pending(Cm cm, Path root) throws CmException {
        return pending(cm.write(List.of("status", spell(root), "--machinereadable", "--noheader", "--fieldseparator=|",
                "--added", "--checkout", "--changed", "--copied", "--replaced", "--deleted", "--localdeleted", "--moved", "--localmoved", "--private")), root);
    }

    static List<Pending> pending(String output, Path root) throws CmException {
        List<Pending> out = new ArrayList<>();
        for (String line : output.split("\\R")) {
            // Files of a merge that still hold conflict markers; they are listed as changed too.
            if (line.isBlank() || line.startsWith("CONFLICT_MARKERS|")) continue;
            // KIND|[similarity|old path|]path|is a folder|merges
            String[] f = line.split("\\|", -1);
            int folder = f.length - 1;
            while (folder > 1 && !f[folder].equalsIgnoreCase("true") && !f[folder].equalsIgnoreCase("false")) folder--;
            if (folder < 2) throw new CmException("Unexpected line in the answer of cm status: " + line);
            out.add(new Pending(f[0], server(f[folder - 1], root), folder > 3 ? server(f[folder - 2], root) : null, Boolean.parseBoolean(f[folder].toLowerCase(Locale.ROOT)), folder + 1 < f.length && !f[folder + 1].isBlank() && !f[folder + 1].equals("NO_MERGES")));
        }
        return out;
    }

    private static String server(String path, Path root) throws CmException {
        String p = path.replace('\\', '/'), r = spell(root);
        if (key(p).equals(key(r))) return "/";
        if (!key(p).startsWith(key(r) + "/")) throw new CmException(path + " is not in the workspace " + root);
        return p.substring(r.length());
    }

    /**
     * As {@link #obstacles(List, List)}, without files that were only saved again: Unity does that to hundreds, Plastic then calls
     * them changed, but cm replaces them as if they were not.
     */
    public static List<String> obstacles(Cm cm, Path root, String repository, int loaded, List<Pending> pending, List<FileChange> changes) throws CmException {
        List<Pending> edited = new ArrayList<>();
        for (Pending p : blocking(pending, changes)) if (p.kind.equals("CH") && !p.directory) edited.add(p);
        Set<String> same = same(cm, root, repository, loaded, edited);
        return obstacles(pending.stream().filter(p -> !same.contains(p.path)).toList(), changes);
    }

    /** Which of the edited files still have the content of the loaded changeset. */
    public static Set<String> same(Cm cm, Path root, String repository, int loaded, List<Pending> edited) throws CmException {
        if (edited.isEmpty() || loaded < 0) return Set.of();
        Set<String> folders = new TreeSet<>(), same = new HashSet<>();
        for (Pending p : edited) folders.add(p.path.substring(0, Math.max(1, p.path.lastIndexOf('/'))));
        List<String> args = new ArrayList<>(List.of("ls"));
        args.addAll(folders);
        args.addAll(List.of("--tree=" + loaded + "@" + repository, "--format={hash}|{path}"));
        Map<String, String> hashes = new HashMap<>();
        for (String line : cm.write(args).split("\\R")) {
            int at = line.indexOf('|');
            if (at > 0) hashes.put(key(line.substring(at + 1)), line.substring(0, at));
        }
        for (Pending p : edited) if (hash(root.resolve(p.path.substring(1))).equals(hashes.get(key(p.path)))) same.add(p.path);
        return same;
    }

    /** As cm writes it; empty when the file cannot be read. */
    private static String hash(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest md5 = MessageDigest.getInstance("MD5");
            byte[] part = new byte[1 << 16];
            for (int n; (n = in.read(part)) > 0; ) md5.update(part, 0, n);
            return Base64.getEncoder().encodeToString(md5.digest());
        } catch (IOException | NoSuchAlgorithmException e) {
            return "";
        }
    }

    /**
     * What keeps a workspace from switching, one line for each item. cm itself refuses added, moved and checked-out items, but it
     * silently brings back what was deleted or moved by hand, and leaves an edited file at an old revision when the other branch has a newer one.
     * {@code changes}: from the loaded changeset to the one to switch to.
     */
    static List<String> obstacles(List<Pending> pending, List<FileChange> changes) {
        List<String> out = new ArrayList<>();
        for (Pending p : blocking(pending, changes))
            out.add(p.path.substring(1) + " (" + (!p.carried() ? p.word() : p.isPrivate() ? "not added here, but part of the other branch" : "changed here and different on the other branch") + ")");
        return out;
    }

    private static List<Pending> blocking(List<Pending> pending, List<FileChange> changes) {
        Set<String> touched = new HashSet<>();
        List<String> folders = new ArrayList<>();
        for (FileChange c : changes) {
            for (String p : new String[]{c.oldPath(), c.newPath()}) {
                if (p == null) continue;
                touched.add(key(p));
                if (c.directory()) folders.add(key(p) + "/");
            }
        }
        List<Pending> out = new ArrayList<>();
        for (Pending p : pending) {
            String path = key(p.path);
            boolean differs = touched.contains(path) || folders.stream().anyMatch(path::startsWith);
            if (!p.carried() || differs && !p.directory) out.add(p);
        }
        return out;
    }

    /** {@code progress} gets cm's own lines while it downloads. */
    public static void switchTo(Cm cm, Path root, String repository, String branch, Consumer<String> progress) throws CmException {
        cm.write(List.of("switch", "br:" + branch + "@" + repository, "--workspace=" + spell(root), "--noinput"), progress);
    }

    /** A backslash before a closing quote would escape it. */
    static String spell(Path root) {
        String p = root.toString().replace('\\', '/');
        return p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
    }

    private static String key(String path) {
        return path.toLowerCase(Locale.ROOT);
    }
}
