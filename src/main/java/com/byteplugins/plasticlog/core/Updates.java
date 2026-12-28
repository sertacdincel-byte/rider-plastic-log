package com.byteplugins.plasticlog.core;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Brings a workspace to the newest changeset of its branch. */
public final class Updates {
    /**
     * {@code same}: files that were only saved again and have to be taken back first, or cm calls them a conflict.
     * {@code edits}: files changed on both sides. {@code obstacles}: why it cannot be done, one line for each item.
     */
    public record Plan(List<Branches.Pending> same, List<Branches.Pending> edits, List<String> obstacles) {}

    private Updates() {}

    /** {@code changes}: from the loaded changeset to the newest one. */
    public static Plan plan(Cm cm, Path root, String repository, int loaded, List<Branches.Pending> pending, List<FileChange> changes) throws CmException {
        List<Branches.Pending> both = plan(pending, changes, Set.of()).edits;
        List<Branches.Pending> suspects = new ArrayList<>(both);
        for (Branches.Pending p : pending) if (edited(p) && !both.contains(p)) suspects.add(p);
        Map<String, FileChange> touched = touched(changes);
        suspects.removeIf(p -> !both.contains(p) && !touched.containsKey(key(p.path())) && !below(p, changes));
        return plan(pending, changes, Branches.same(cm, root, repository, loaded, suspects));
    }

    static Plan plan(List<Branches.Pending> pending, List<FileChange> changes, Set<String> unchanged) {
        Plan out = new Plan(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        Map<String, FileChange> touched = touched(changes);
        for (Branches.Pending p : pending) {
            String name = p.path().substring(1);
            // cm brings these back without a word, whether the update touches them or not.
            if (p.kind().contains("LD") || p.kind().contains("LM")) {
                out.obstacles.add(name + " (" + p.word() + " by hand; an update would bring " + (p.kind().contains("LM") ? "the old one" : "it") + " back)");
                continue;
            }
            FileChange c = touched.get(key(p.path()));
            if (c == null && p.oldPath() != null) c = touched.get(key(p.oldPath()));
            boolean below = below(p, changes);
            if (c == null && !below) continue;
            if (p.kind().equals("PR")) {
                if (!p.directory()) out.obstacles.add(name + " (not added here, but part of the update)");
            } else if (edited(p)) {
                if (unchanged.contains(p.path())) out.same.add(p);
                else if (c == null || c.newPath() == null) out.obstacles.add(name + " (changed here, deleted or moved on the server)");
                else out.edits.add(p);
            } else if (p.directory() && !p.kind().contains("AD") && !p.kind().contains("CP") && !p.kind().contains("DE") && !p.kind().contains("MV")) {
                // Only checked out because of something in it.
            } else if (!p.kind().equals("MV") || c == null || c.newPath() == null || !c.newPath().equals(c.oldPath())) {
                out.obstacles.add(name + " (" + p.word() + " here and changed on the server)");
            }
        }
        return out;
    }

    private static boolean edited(Branches.Pending p) {
        return !p.directory() && Set.of("CH", "CO").containsAll(List.of(p.kind().split("\\+")));
    }

    private static Map<String, FileChange> touched(List<FileChange> changes) {
        Map<String, FileChange> out = new HashMap<>();
        for (FileChange c : changes) for (String p : new String[]{c.newPath(), c.oldPath()}) if (p != null) out.putIfAbsent(key(p), c);
        return out;
    }

    private static boolean below(Branches.Pending p, List<FileChange> changes) {
        String path = key(p.path());
        for (FileChange c : changes)
            if (c.directory() && c.oldPath() != null && !c.oldPath().equals(c.newPath()) && path.startsWith(key(c.oldPath()) + "/")) return true;
        return false;
    }

    /** All or nothing: without {@code --dontmerge} cm waits for its own merge window, and calls the workspace updated even when that is closed. */
    public static void run(Cm cm, Path root, List<Branches.Pending> same, Consumer<String> progress) throws CmException {
        if (!same.isEmpty()) {
            List<String> undo = new ArrayList<>(List.of("undo"));
            for (Branches.Pending p : same) undo.add(Branches.spell(root) + p.path());
            cm.write(undo);
        }
        cm.write(List.of("update", Branches.spell(root), "--noinput", "--dontmerge", "--machinereadable"), progress);
    }

    private static String key(String path) {
        return path.toLowerCase(Locale.ROOT);
    }
}
