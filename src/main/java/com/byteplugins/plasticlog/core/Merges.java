package com.byteplugins.plasticlog.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Brings the changes of a branch, a changeset or a shelve into a workspace. The result stays there as local changes until it is checked in. */
public final class Merges {
    public enum Kind {
        MERGE("cs:"), CHERRY_PICK("cs:", "--cherrypicking"), REVERT("cs:", "--subtractive"), SHELVE("sh:");

        private final String prefix;
        private final List<String> options;

        Kind(String prefix, String... options) {
            this.prefix = prefix;
            this.options = List.of(options);
        }
    }

    public record Source(Kind kind, int number) {
        String spec(String repository) {
            return kind.prefix + number + "@" + repository;
        }
    }

    /** A file changed on both sides. {@code source} is negative for a shelve. */
    public record Conflict(String path, int base, int source, int destination, String item) {
        /** For {@link Repository#content(String, Runnable)}; null when the file did not exist there. */
        public String spec(int changeset) {
            return changeset == Integer.MIN_VALUE || changeset == -1 ? null : "rev:itemid:" + item + (changeset < 0 ? "#sh:" + -changeset : "#cs:" + changeset);
        }
    }

    /**
     * What cm says about a merge. {@code touched}: server paths, {@code arriving}: those that are new. {@code structure}: conflicts between items instead of contents,
     * to be decided before anything is merged. {@code open}: files left with conflict markers; {@code binary}: files left as they were.
     */
    public record Report(Set<String> touched, Set<String> arriving, List<Conflict> conflicts, List<String> structure, Set<String> open, Set<String> binary, String status) {
        public boolean nothing() {
            return touched.isEmpty();
        }

        /** Merging again does not bring back what was undone since. */
        public boolean already() {
            return status.equals("ALREADY_CONNECTED");
        }
    }

    /**
     * A merge that is not checked in yet. {@code choice}: src, dst or "" for its structure conflicts. {@code edits}: whether there were other local changes.
     * {@code left}: cm left files to itself and has to be told when they are done. {@code open} and {@code binary}: what is still in conflict.
     */
    public record Running(Source source, String title, String choice, boolean edits, boolean left, Set<String> touched, List<Conflict> conflicts, Set<String> open, Set<String> binary) {
        public Running without(String path) {
            Set<String> o = new LinkedHashSet<>(open), b = new LinkedHashSet<>(binary);
            o.remove(path);
            b.remove(path);
            return new Running(source, title, choice, edits, left, touched, conflicts, o, b);
        }

        /** Without the files whose conflict markers were removed by hand. */
        public Running now(Path root) {
            Running r = this;
            for (String p : open) {
                try {
                    if (!Files.readString(root.resolve(p.substring(1)), StandardCharsets.ISO_8859_1).lines().anyMatch(l -> l.startsWith("<<<<<<< destination: "))) r = r.without(p);
                } catch (IOException e) {
                    // Unreadable or gone: still to be looked at.
                }
            }
            return r;
        }

        public boolean resolved() {
            return open.isEmpty() && binary.isEmpty();
        }

        public void save(Path file) throws CmException {
            List<String> lines = new ArrayList<>(List.of("S|" + source.kind + "|" + source.number + "|" + choice + "|" + edits + "|" + left, "N|" + title.replaceAll("\\R", " ")));
            touched.forEach(p -> lines.add("T|" + p));
            conflicts.forEach(c -> lines.add("C|" + c.path + "|" + c.base + "|" + c.source + "|" + c.destination + "|" + c.item));
            open.forEach(p -> lines.add("O|" + p));
            binary.forEach(p -> lines.add("B|" + p));
            try {
                Files.createDirectories(file.getParent());
                Files.write(file, lines, StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new CmException("Cannot note down the merge in " + file, e);
            }
        }

        /** Null when there is none. */
        public static Running load(Path file) {
            try {
                Source source = null;
                String title = "", choice = "";
                boolean edits = false, left = false;
                Set<String> touched = new LinkedHashSet<>(), open = new LinkedHashSet<>(), binary = new LinkedHashSet<>();
                List<Conflict> conflicts = new ArrayList<>();
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    String rest = line.substring(2);
                    switch (line.charAt(0)) {
                        case 'S' -> {
                            String[] f = rest.split("\\|", -1);
                            source = new Source(Kind.valueOf(f[0]), Integer.parseInt(f[1]));
                            choice = f[2];
                            edits = Boolean.parseBoolean(f[3]);
                            left = Boolean.parseBoolean(f[4]);
                        }
                        case 'N' -> title = rest;
                        case 'T' -> touched.add(rest);
                        case 'C' -> conflicts.add(conflict(("C|" + rest).split("\\|", -1)));
                        case 'O' -> open.add(rest);
                        case 'B' -> binary.add(rest);
                        default -> throw new IllegalArgumentException(line);
                    }
                }
                return source == null ? null : new Running(source, title, choice, edits, left, touched, conflicts, open, binary);
            } catch (IOException | CmException | RuntimeException e) {
                return null;
            }
        }
    }

    private static final Pattern SIGN_IN = Pattern.compile("(?is)\\s*<(\\w*(?:Security|WorkingMode|Password|Token|User)\\w*)(?:\\s[^>]*)?(?:/>|>.*?</\\1>)");

    private Merges() {}

    /** Nothing is changed. */
    public static Report preview(Cm cm, Path root, String repository, Source source, Path settings) throws CmException {
        return report(cm.inside(root, args(source, repository, settings, false, ""), line -> {}), false);
    }

    /** {@code choice}: src, dst or "". */
    public static Report merge(Cm cm, Path root, String repository, Source source, String choice, Path settings, Consumer<String> progress) throws CmException {
        return report(cm.inside(root, args(source, repository, settings, true, choice), progress), true);
    }

    /** Bringing back a shelve, cm keeps the local version of a binary file without a word, so these have to be known beforehand. */
    public static Set<String> unsaid(Cm cm, String repository, Source source, List<Conflict> conflicts) throws CmException {
        if (source.kind != Kind.SHELVE || conflicts.isEmpty()) return Set.of();
        Set<String> out = new LinkedHashSet<>();
        for (Conflict c : conflicts) {
            String types = cm.text(() -> {}, "find", "revision", "where itemid=" + c.item + " and changeset=" + c.destination + " on repository '" + repository + "'", "--format={type}", "--nototal");
            if (!types.strip().equals("txt")) out.add(c.path);
        }
        return out;
    }

    /** Only when every conflict is resolved: cm takes the files as they are now for the result. */
    public static void finish(Cm cm, Path root, String repository, Running running, Path settings) throws CmException {
        List<String> args = args(running.source, repository, settings, true, running.choice);
        args.add("--keepdestination");
        Report r = report(cm.inside(root, args, line -> {}), true);
        if (!r.open.isEmpty() || !r.binary.isEmpty()) throw new CmException("Still in conflict: " + String.join(", ", r.open) + String.join(", ", r.binary));
    }

    private static List<String> args(Source source, String repository, Path settings, boolean merge, String choice) {
        List<String> args = new ArrayList<>(List.of("merge", source.spec(repository)));
        args.addAll(source.kind.options);
        args.addAll(List.of("--machinereadable", "--fieldseparator=|"));
        if (merge) args.addAll(List.of("--merge", "--conflict-markers"));
        // With this option cm ignores the choice as well.
        if (choice.isEmpty()) args.add("--nointeractiveresolution");
        else args.add("--automaticresolution=all-" + choice);
        if (settings != null) args.add("--clientconf=" + settings.toString().replace('\\', '/'));
        return args;
    }

    static Report report(Cm.Answer answer, boolean merged) throws CmException {
        Set<String> touched = new LinkedHashSet<>(), arriving = new LinkedHashSet<>(), open = new LinkedHashSet<>(), binary = new LinkedHashSet<>();
        List<Conflict> conflicts = new ArrayList<>();
        List<String> structure = new ArrayList<>(), other = new ArrayList<>();
        String status = "";
        for (String line : answer.text().split("\\R")) {
            if (line.isBlank()) continue;
            String[] f = line.split("\\|", -1);
            switch (f[0]) {
                case "FILE_SRC", "APPLY", "FILE_CONFLICT", "DIR_CONFLICT" -> {
                    for (int i = 1; i < f.length; i++) if (f[i].startsWith("/")) touched.add(f[i]);
                    if (f[0].equals("APPLY") && f.length > 2 && f[1].equals("ADD")) arriving.add(f[2]);
                    if (f[0].equals("APPLY") && f.length > 3 && f[1].equals("MV") && !f[2].equalsIgnoreCase(f[3])) arriving.add(f[3]);
                    if (f[0].equals("FILE_CONFLICT")) conflicts.add(conflict(f));
                    if (f[0].equals("DIR_CONFLICT")) structure.add(f.length > 5 ? f[2] + ": theirs " + f[4] + ", mine " + f[5] : line);
                }
                case "CONFLICT_MARKERS" -> open.add(f[1]);
                case "UNRESOLVED" -> binary.add(f[1]);
                case "STATUS" -> status = f.length > 1 ? f[1] : "";
                default -> {
                    if (!f[0].startsWith("DO_") && !f[0].equals("DIS_OP_WARN")) other.add(line);
                }
            }
        }
        // It also reports failure when it only left conflicts behind.
        boolean explained = answer.code() == 0 || merged && !(open.isEmpty() && binary.isEmpty());
        if (!explained || other.stream().anyMatch(l -> l.startsWith("Error:"))) throw new CmException(other.isEmpty() ? "cm merge failed without saying why" : String.join("\n", other.subList(0, Math.min(8, other.size()))));
        return new Report(touched, arriving, conflicts, structure, open, binary, status);
    }

    private static Conflict conflict(String[] f) throws CmException {
        if (f.length < 6) throw new CmException("Unexpected conflict in the answer of cm merge: " + String.join("|", f));
        return new Conflict(f[1], number(f[2]), number(f[3]), number(f[4]), f[5]);
    }

    private static int number(String s) {
        try {
            return Integer.parseInt(s.strip());
        } catch (NumberFormatException e) {
            return Integer.MIN_VALUE;
        }
    }

    /**
     * Local changes the merge would mix with, one line for each. cm would merge into an edited file and rename one it does not control;
     * after that nobody could take the merge back without losing the edit.
     * {@code same}: files that count as changed although their content is not.
     */
    public static List<String> obstacles(Path root, Report preview, List<Branches.Pending> pending, Set<String> same) {
        Set<String> touched = new HashSet<>();
        for (String t : preview.touched) touched.add(key(t));
        List<String> out = new ArrayList<>();
        Set<String> named = new HashSet<>();
        for (Branches.Pending p : pending) {
            named.add(key(p.path()));
            if (same.contains(p.path())) continue;
            boolean overlaps = false;
            for (String own : new String[]{p.path(), p.oldPath()}) {
                if (own == null) continue;
                String k = key(own);
                // A folder being controlled or checked out says nothing about what is in it.
                overlaps |= touched.contains(k) || touched.stream().anyMatch(t -> k.startsWith(t + "/") || p.directory() && !p.kind().equals("CO") && !p.kind().equals("PR") && t.startsWith(k + "/"));
            }
            if (overlaps && !(p.directory() && p.kind().equals("PR")) ) out.add(p.path().substring(1) + " (" + (p.kind().equals("PR") ? "not added here, but part of the merge" : p.word() + " here and part of the merge") + ")");
        }
        // Ignored files are not among the pending ones.
        for (String t : preview.arriving) if (!named.contains(key(t)) && Files.isRegularFile(root.resolve(t.substring(1)))) out.add(t.substring(1) + " (ignored here, but part of the merge)");
        return out.stream().distinct().toList();
    }

    /** Takes back exactly what the merge touched. Edits made to those files since are lost with it. */
    public static List<String> undo(Cm cm, Path root, Running running, List<Branches.Pending> pending) throws CmException {
        List<Branches.Pending> mine = part(running, pending);
        if (mine.isEmpty()) return List.of();
        List<String> args = new ArrayList<>(List.of("undo"));
        Set<String> paths = new LinkedHashSet<>(), seen = new HashSet<>();
        // cm fails on a path that is named twice, and a replaced item is pending twice.
        for (Branches.Pending p : mine) if (seen.add(key(p.path()))) paths.add(p.path());
        for (String p : paths) args.add(Branches.spell(root) + p);
        cm.write(args);
        return List.copyOf(paths);
    }

    /** The pending items that came with the merge. */
    public static List<Branches.Pending> part(Running running, List<Branches.Pending> pending) {
        Set<String> touched = new HashSet<>();
        running.touched.forEach(t -> touched.add(key(t)));
        return pending.stream().filter(p -> !p.kind().equals("PR") && (touched.contains(key(p.path())) || p.oldPath() != null && touched.contains(key(p.oldPath())) || p.merged() && touched.stream().anyMatch(t -> key(p.path()).startsWith(t + "/")))).toList();
    }

    /**
     * The user's own cm settings with one difference: cm refuses to merge while anything is changed in the workspace.
     * Without what belongs to signing in, which must not be copied; a merge only changes the workspace.
     */
    public static String settings(String own) {
        String s = SIGN_IN.matcher(own).replaceAll("").replaceAll("(?s)\\s*<MergeWithPendingChanges>.*?</MergeWithPendingChanges>|\\s*<MergeWithPendingChanges\\s*/>", "");
        int end = s.lastIndexOf("</");
        // cm needs this one to merge a text file and breaks off halfway without it.
        String server = s.contains("<WorkspaceServer>") ? "" : "  <WorkspaceServer>local</WorkspaceServer>\n";
        if (end < 0) return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<ClientConfigData>\n" + server + "  <MergeWithPendingChanges>yes</MergeWithPendingChanges>\n</ClientConfigData>\n";
        return s.substring(0, end).stripTrailing() + "\n" + server + "  <MergeWithPendingChanges>yes</MergeWithPendingChanges>\n" + s.substring(end);
    }

    /** Where cm keeps the user's settings. */
    public static Path ownSettings() {
        String local = System.getenv("LOCALAPPDATA");
        return local != null && System.getProperty("os.name", "").startsWith("Windows") ? Path.of(local, "plastic4", "client.conf") : Path.of(System.getProperty("user.home"), ".plastic4", "client.conf");
    }

    static String key(String path) {
        return path.toLowerCase(Locale.ROOT);
    }
}
