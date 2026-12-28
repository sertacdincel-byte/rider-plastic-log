package com.byteplugins.plasticlog.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;

/** Checks the core against a real workspace without writing to it: Cli <workspace> [number of changesets to open]. */
public final class Cli {
    private static int problems;

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        int sample = args.length > 1 ? Integer.parseInt(args[1]) : 24;
        Path dir = Files.createTempDirectory("plasticlog");
        Runnable go = () -> {};
        Workspace w = Workspace.read(root);
        check(w.changeset() >= 0, "loaded changeset read from the workspace: " + w.changeset());
        Repository r = new Repository(new Cm(Cm.locate(), dir), w.repository(), dir.resolve("cache"));

        long t = System.nanoTime();
        Snapshot s = r.load(null, go);
        long links = s.changesets.stream().filter(c -> s.parents(c.id()).size() > 1).count();
        System.out.printf("first load %d ms: %d changesets, %d merges, %d branches, %d labels%n", ms(t), s.changesets.size(), links, s.branches.size(), s.labels.size());
        t = System.nanoTime();
        Snapshot again = r.load(s, go);
        System.out.printf("refresh %d ms%n", ms(t));
        check(again.changesets.size() >= s.changesets.size(), "refresh keeps the changesets");
        check(again.changesets.stream().allMatch(c -> s.get(c.id()) == null || again.parents(c.id()).equals(s.parents(c.id()))), "refresh keeps the merge links");
        check(s.changesets.stream().filter(c -> s.parents(c.id()).isEmpty()).count() == 1, "exactly one changeset has no parent");
        check(s.changesets.stream().map(Changeset::hash).distinct().count() == s.changesets.size(), "hashes are unique");
        check(w.branch() == null || s.branches.containsKey(w.branch()), "the current branch is among the branches");
        check(s.containingBranches(s.changesets.getLast().id()).size() == s.branches.size(), "every branch contains the first changeset");

        List<String> newest = s.changesets.stream().limit(25).map(s::message).toList();
        System.out.printf("of the newest %d: %d merges, %d cherry-picks, %d reverts, %d without any comment%n", newest.size(), newest.stream().filter(m -> m.startsWith("Merge ")).count(), newest.stream().filter(m -> m.startsWith("Cherry-pick ")).count(),
                newest.stream().filter(m -> m.startsWith("Revert ")).count(), newest.stream().filter("(no comment)"::equals).count());
        newest.stream().limit(6).forEach(m -> System.out.println("        " + m));

        // Only asks what a merge would do. Without --merge cm changes nothing.
        t = System.nanoTime();
        List<Branches.Pending> pending = Branches.pending(new Cm(Cm.locate(), dir), root);
        Path own = Merges.ownSettings(), settings = dir.resolve("merge.conf");
        Files.writeString(settings, Merges.settings(Files.isRegularFile(own) ? Files.readString(own).replace("\uFEFF", "") : ""));
        java.util.Set<Integer> have = s.reachable(List.of(w.changeset()));
        for (java.util.Map.Entry<String, Integer> b : s.branches.entrySet().stream().filter(e -> !have.contains(e.getValue())).sorted(java.util.Map.Entry.<String, Integer>comparingByValue().reversed()).limit(2).toList()) {
            Merges.Report report = Merges.preview(new Cm(Cm.locate(), dir), root, w.repository(), new Merges.Source(Merges.Kind.MERGE, b.getValue()), settings);
            System.out.printf("merging %s would touch %d items, %d conflicts, %d structure conflicts, %d in the way%n", b.getKey(), report.touched().size(), report.conflicts().size(), report.structure().size(), Merges.obstacles(root, report, pending, java.util.Set.of()).size());
        }
        // What an update would do, or for a workspace that is up to date, what it would have done from ten changesets earlier.
        int head = s.branches.getOrDefault(w.branch(), w.changeset()), from = head > w.changeset() ? w.changeset() : s.changesets.stream().filter(c -> c.branch().equals(w.branch()) && c.id() <= w.changeset()).skip(3).findFirst().map(Changeset::id).orElse(-1);
        if (from > 0) {
            List<FileChange> coming = r.between(from, head, () -> {});
            Updates.Plan plan = Updates.plan(new Cm(Cm.locate(), dir), root, w.repository(), w.changeset(), pending, coming);
            System.out.printf("loaded cs:%d, newest cs:%d; from cs:%d: %d changed files, %d of the local changes only saved again, %d on both sides, %d in the way%n", w.changeset(), head, from, coming.size(), plan.same().size(), plan.edits().size(), plan.obstacles().size());
            plan.obstacles().stream().limit(5).forEach(o -> System.out.println("        " + o));
        }
        // cm lists them in no fixed order.
        java.util.Set<Branches.Pending> then = new java.util.HashSet<>(pending), now = new java.util.HashSet<>(Branches.pending(new Cm(Cm.locate(), dir), root)), gone = new java.util.HashSet<>(then);
        gone.removeAll(now);
        now.removeAll(then);
        check(gone.isEmpty() && now.isEmpty(), "asking changed nothing in the workspace, " + ms(t) + " ms; gone " + gone + ", new " + now);

        List<Changeset> picked = new ArrayList<>();
        for (int i = 0; i < sample; i++) picked.add(s.changesets.get(i * Math.max(1, s.changesets.size() / 3 / sample)));
        t = System.nanoTime();
        AtomicInteger files = new AtomicInteger();
        List<Callable<List<FileChange>>> diffs = new ArrayList<>();
        for (Changeset c : picked) diffs.add(() -> r.changes(c, go));
        List<List<FileChange>> changes = Repository.together(diffs, go);
        changes.forEach(l -> files.addAndGet(l.size()));
        System.out.printf("%d changesets with %d files %d ms%n", picked.size(), files.get(), ms(t));
        t = System.nanoTime();
        for (int i = 0; i < picked.size(); i++) check(r.changes(picked.get(i), go).equals(changes.get(i)), null);
        System.out.printf("the same from the cache %d ms%n", ms(t));

        // Each side must be the file as it was in the changeset and in its parent; asked by path, which does not go through the diff.
        List<Callable<String>> sides = new ArrayList<>();
        for (int i = 0; i < picked.size(); i++) {
            Changeset c = picked.get(i);
            List<FileChange> l = changes.get(i).stream().filter(f -> f.oldSpec() != null || f.newSpec() != null).toList();
            for (FileChange f : l.isEmpty() ? l : List.of(l.getFirst(), l.get(l.size() / 2))) sides.add(() -> sides(r, c, f));
        }
        t = System.nanoTime();
        for (String wrong : Repository.together(sides, go)) check(wrong.isEmpty(), wrong.isEmpty() ? null : wrong);
        System.out.printf("%d files compared on both sides %d ms%n", sides.size(), ms(t));
        // A file that was cherry-picked: the changesets its history names must have changed it, the other cherry-picks must not.
        t = System.nanoTime();
        Snapshot.Merge last = s.merges.stream().filter(Snapshot.Merge::cherryPick).max(java.util.Comparator.comparingInt(Snapshot.Merge::target)).orElse(null);
        FileChange file = last == null ? null : r.changes(s.get(last.target()), go).stream().filter(f -> f.oldSpec() != null && f.newSpec() != null).findFirst().orElse(null);
        if (file != null) {
            java.util.Set<Integer> touching = r.touching(s, file.newPath(), false, last.target(), go);
            check(touching.contains(last.target()), "the history of " + file.newPath().substring(file.newPath().lastIndexOf('/') + 1) + " has cherry-pick " + last.target() + " among " + touching.size());
            // One that is a merge as well may have got the file from the merge, and is then left out on purpose.
            List<Snapshot.Merge> picks = s.merges.stream().filter(m -> m.cherryPick() && s.parents(m.target()).size() == 1).toList();
            List<Callable<Boolean>> asked = new ArrayList<>();
            java.util.Random random = new java.util.Random(1);
            for (int i = 0; i < sample; i++) {
                Changeset c = s.get(picks.get(random.nextInt(picks.size())).target());
                asked.add(() -> r.changes(c, go).stream().anyMatch(f -> file.newPath().equals(f.newPath())) == touching.contains(c.id()));
            }
            long right = Repository.together(asked, go).stream().filter(x -> x).count();
            check(right == asked.size(), right + " of " + asked.size() + " cherry-picks judged right, " + ms(t) + " ms");
        }
        System.out.println(problems == 0 ? "OK" : problems + " PROBLEMS");
        System.exit(problems == 0 ? 0 : 1);
    }

    private static String sides(Repository r, Changeset c, FileChange f) throws CmException {
        Runnable go = () -> {};
        String wrong = "";
        if (f.oldSpec() != null && !Arrays.equals(r.content(f.oldSpec(), go), r.content("serverpath:" + f.oldPath() + "#cs:" + c.parent(), go))) wrong += "before of " + f + " in " + c.id() + " ";
        if (f.newSpec() != null && !Arrays.equals(r.content(f.newSpec(), go), r.content("serverpath:" + f.newPath() + "#cs:" + c.id(), go))) wrong += "after of " + f + " in " + c.id();
        return wrong;
    }

    private static long ms(long since) {
        return (System.nanoTime() - since) / 1_000_000;
    }

    private static void check(boolean ok, String what) {
        if (!ok) problems++;
        if (what != null) System.out.println((ok ? "ok      " : "PROBLEM ") + what);
    }
}
