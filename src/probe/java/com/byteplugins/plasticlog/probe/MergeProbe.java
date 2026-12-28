package com.byteplugins.plasticlog.probe;

import com.byteplugins.plasticlog.BranchOperations;
import com.byteplugins.plasticlog.MergeOperations;
import com.byteplugins.plasticlog.core.Merges;
import com.byteplugins.plasticlog.core.Shelves;
import com.byteplugins.plasticlog.core.Workspace;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.AbstractVcs;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangeListManager;
import com.intellij.openapi.vcs.changes.CommitContext;
import com.intellij.openapi.vcs.changes.LocalChangeList;
import com.intellij.openapi.vcs.merge.MergeData;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;

/** Merges, cherry-picks, reverts, labels and shelves. Ends on /main without local changes. */
final class MergeProbe {
    private static final String LINES = "a\nb\nc\nd\ne\nf\ng\n";

    private final Probe probe;
    private final Project project;
    private final AbstractVcs vcs;
    private final VirtualFile root;
    private final Path ws;
    private final BranchProbe screen;
    private final BranchOperations branches;
    private final MergeOperations merges;
    private String dir;

    MergeProbe(Probe probe, Project project, AbstractVcs vcs, VirtualFile root, Path ws, BranchProbe screen) {
        this.probe = probe;
        this.project = project;
        this.vcs = vcs;
        this.root = root;
        this.ws = ws;
        this.screen = screen;
        this.branches = project.getService(BranchOperations.class);
        this.merges = project.getService(MergeOperations.class);
    }

    void run() throws Exception {
        for (String id : List.of("PlasticLog.Revert", "PlasticLog.NewLabel", "PlasticLog.ResolveConflicts", "PlasticLog.AbortMerge", "PlasticLog.Shelves", "PlasticLog.Shelve", "Vcs.CherryPick"))
            probe.check(ActionManager.getInstance().getAction(id) != null, "action " + id);
        probe.check(com.intellij.dvcs.cherrypick.VcsCherryPickManager.getInstance(project).getCherryPickerFor(vcs.getKeyInstanceMethod()) != null, "Rider's own Cherry-Pick knows Plastic");

        long now = System.currentTimeMillis();
        dir = "probe " + now;
        Files.createDirectories(ws.resolve(dir));
        write("t.txt", LINES);
        write("pic.bin", "x\0\1base");
        write("gone.txt", Probe.unique());
        write("other.txt", Probe.unique());
        write("keep.txt", Probe.unique());
        probe.update(project, root);
        probe.add(project, root, dir + "/t.txt", dir + "/pic.bin", dir + "/gone.txt", dir + "/other.txt", dir + "/keep.txt");
        commit("base");
        int base = loaded();
        String source = branch("source " + now, base);
        write("t.txt", LINES.replace("b\n", "THEIRS\n"));
        write("pic.bin", "x\0\1their picture");
        write("new ğ.txt", "new\n");
        Files.delete(at("gone.txt"));
        Files.move(at("other.txt"), at("renamed.txt"));
        probe.update(project, root);
        probe.add(project, root, dir + "/new ğ.txt");
        commit("the source ş");
        int theirs = loaded();
        branches.switchNow(root, "/main", s -> {});

        // A cherry-pick beside an unrelated edit.
        write("keep.txt", "my edit\n");
        Merges.Source pick = new Merges.Source(Merges.Kind.CHERRY_PICK, theirs);
        String title = "Cherry-pick " + now;
        MergeOperations.Outcome o = merges.mergeNow(root, pick, title, title + " comment", c -> null, s -> {});
        probe.check(o.running() != null && o.running().resolved(), "a cherry-pick beside an unrelated edit: " + o.obstacles() + o.said());
        probe.check(read("t.txt").contains("THEIRS") && read("pic.bin").equals("x\0\1their picture") && Files.exists(at("new ğ.txt")) && !Files.exists(at("gone.txt")) && Files.exists(at("renamed.txt")) && read("keep.txt").equals("my edit\n"), "the files have both");
        probe.check(VfsUtilCore.loadText(root.findFileByRelativePath(dir + "/t.txt")).contains("THEIRS"), "Rider sees it without being told");
        LocalChangeList list = list(title, 5);
        probe.check(list != null && list.getChanges().size() == 5 && (title + " comment").equals(list.getComment()), "all five changes are in a list of their own with the comment: " + names(list));
        probe.check(names(ChangeListManager.getInstance(project).getDefaultChangeList()).contains("keep.txt"), "the edit stays in the other one");
        List<VcsException> partly = vcs.getCheckinEnvironment().commit(List.copyOf(list.getChanges()).subList(0, 2), "part", new CommitContext(), new HashSet<>());
        probe.check(!partly.isEmpty(), "a part of it is refused: " + partly);
        List<String> left = probe.checkin(project, vcs, List.copyOf(list.getChanges()), title);
        probe.check(left.equals(List.of("keep.txt")), "only the edit is left after committing it: " + left);
        int picked = loaded();
        probe.check(link(theirs, picked, "cherrypick"), "Plastic knows where it came from");
        probe.check(merges.running(root) == null, "nothing to abort any more");
        o = merges.mergeNow(root, pick, title, "", c -> null, s -> {});
        probe.check(o.running() == null && o.said().contains("already has"), "a second time: " + o.said());

        // A revert, taken back, then done for good.
        Merges.Source revert = new Merges.Source(Merges.Kind.REVERT, picked);
        merges.mergeNow(root, revert, "Revert " + now, "", c -> null, s -> {});
        probe.check(read("t.txt").equals(LINES) && Files.exists(at("gone.txt")) && Files.exists(at("other.txt")) && !Files.exists(at("new ğ.txt")), "a revert");
        try {
            merges.mergeNow(root, pick, title, "", c -> null, s -> {});
            probe.check(false, "a second merge is refused");
        } catch (VcsException e) {
            probe.check(e.getMessage().contains("not committed yet"), "a second merge is refused: " + e.getMessage());
        }
        list("Revert " + now, 5);
        merges.abortNow(root);
        probe.check(read("t.txt").contains("THEIRS") && !Files.exists(at("gone.txt")) && Files.exists(at("new ğ.txt")) && Files.exists(at("renamed.txt")) && read("keep.txt").equals("my edit\n") && merges.running(root) == null, "aborting takes back only the revert");
        probe.update(project, root);
        probe.check(names(probe.changes(project, dir)).equals(List.of("keep.txt")), "only the edit is pending: " + names(probe.changes(project, dir)));
        probe.check(BranchProbe.within(10, () -> ChangeListManager.getInstance(project).findChangeList("Revert " + now) == null), "its change list is gone");
        merges.mergeNow(root, revert, "Revert " + now, "", c -> null, s -> {});
        probe.checkin(project, vcs, List.copyOf(list("Revert " + now, 5).getChanges()), "");
        probe.check(link(picked, loaded(), "cherrypicksubtractive"), "Plastic knows it as a revert");
        BranchProbe.cm("undo", at("keep.txt").toString());

        // What would collide.
        branch("mine " + now, base);
        write("t.txt", "my own\n");
        write("new ğ.txt", "mine\n");
        Files.setLastModifiedTime(at("pic.bin"), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 5000));
        o = merges.mergeNow(root, new Merges.Source(Merges.Kind.MERGE, theirs), "x", "", c -> null, s -> {});
        probe.check(o.running() == null && o.obstacles().size() == 2 && o.obstacles().toString().contains("t.txt") && o.obstacles().toString().contains("new ğ.txt") && read("t.txt").equals("my own\n") && read("new ğ.txt").equals("mine\n"), "refused, a file that was only saved again is not named: " + o.obstacles());
        Files.delete(at("new ğ.txt"));

        // Conflicts in a text and in a binary file, resolved one after the other.
        write("t.txt", LINES.replace("b\n", "MINE\n"));
        write("pic.bin", "x\0\1my own picture");
        probe.update(project, root);
        commit("my side");
        int ours = loaded();
        write("keep.txt", "my edit\n");
        String merge = "Merge " + now;
        o = merges.mergeNow(root, new Merges.Source(Merges.Kind.MERGE, theirs), merge, merge, c -> null, s -> {});
        probe.check(o.running() != null && o.running().open().equals(java.util.Set.of("/" + dir + "/t.txt")) && o.running().binary().equals(java.util.Set.of("/" + dir + "/pic.bin")), "two files in conflict: " + (o.running() == null ? o : o.running().open() + " " + o.running().binary()));
        list = list(merge, 5);
        probe.check(names(list).containsAll(List.of("t.txt", "pic.bin", "new ğ.txt", "renamed.txt", "gone.txt")), "all of it is listed while it is in conflict: " + names(list));
        LocalChangeList in = list;
        probe.check(in.getChanges().stream().filter(c -> c.getFileStatus() == com.intellij.openapi.vcs.FileStatus.MERGED_WITH_CONFLICTS).count() == 2 && vcs.getMergeProvider() != null, "Rider marks the two in conflict, with its own Resolve");
        probe.check(names(ChangeListManager.getInstance(project).getDefaultChangeList()).contains("keep.txt"), "the edit is still listed too");
        VirtualFile text = root.findFileByRelativePath(dir + "/t.txt"), picture = root.findFileByRelativePath(dir + "/pic.bin");
        var provider = merges.provider();
        MergeData d = provider.loadRevisions(text), p = provider.loadRevisions(picture);
        probe.check(text(d.ORIGINAL).equals(LINES) && text(d.LAST).contains("THEIRS") && text(d.CURRENT).contains("MINE") && !provider.isBinary(text), "the three versions of the text");
        probe.check(text(p.ORIGINAL).equals("x\0\1base") && text(p.LAST).equals("x\0\1their picture") && text(p.CURRENT).equals("x\0\1my own picture") && provider.isBinary(picture), "the three versions of the picture");
        probe.check(!vcs.getCheckinEnvironment().commit(List.copyOf(list.getChanges()), "too early", new CommitContext(), new HashSet<>()).isEmpty(), "committing with conflicts is refused");
        write("t.txt", LINES.replace("b\n", "BOTH\n"));
        Merges.Running r = merges.resolvedNow(root, List.of(text));
        probe.check(r.open().isEmpty() && !r.resolved(), "the text is done, the picture is not");
        Files.write(at("pic.bin"), p.LAST);
        r = merges.resolvedNow(root, List.of(picture));
        probe.check(r.resolved() && read("t.txt").contains("BOTH") && read("pic.bin").equals("x\0\1their picture") && read("keep.txt").equals("my edit\n"), "both are done and kept as they were decided");
        probe.update(project, root);
        left = probe.checkin(project, vcs, List.copyOf(list(merge, 5).getChanges()), merge);
        probe.check(left.equals(List.of("keep.txt")) && link(theirs, loaded(), "merge"), "the merge is committed, the edit is left: " + left);
        BranchProbe.cm("undo", at("keep.txt").toString());

        // The same conflict through the menu; the window is closed without deciding anything.
        branch("again " + now, ours);
        Method menu = MergeOperations.class.getDeclaredMethod("mergeBranch", VirtualFile.class, String.class);
        menu.setAccessible(true);
        screen.dialogs.clear();
        ApplicationManager.getApplication().invokeAndWait(() -> BranchProbe.invoke(menu, merges, root, source));
        probe.check(BranchProbe.within(25, () -> screen.notifications.stream().anyMatch(n -> n.contains("still in conflict"))), "closing Rider's conflict window leaves the merge open: " + screen.dialogs + " " + screen.notifications);
        probe.check(screen.dialogs.stream().anyMatch(x -> x.contains("Accept Yours") || x.contains("Conflicts")) && merges.running(root) != null && !merges.running(root).resolved(), "it was Rider's own window");
        // What "Resolve" in the Commit tab does for each file.
        VirtualFile t = root.findFileByRelativePath(dir + "/t.txt"), pic = root.findFileByRelativePath(dir + "/pic.bin");
        write("t.txt", LINES.replace("b\n", "FROM THE TAB\n"));
        ApplicationManager.getApplication().invokeAndWait(() -> List.of(t, pic).forEach(vcs.getMergeProvider()::conflictResolvedForFile));
        probe.check(BranchProbe.within(25, () -> {
            try {
                return merges.running(root).resolved();
            } catch (VcsException e) {
                return false;
            }
        }) && BranchProbe.within(10, () -> screen.notifications.stream().anyMatch(n -> n.contains("not committed yet"))) && read("t.txt").contains("FROM THE TAB"), "resolving in the Commit tab finishes the merge: " + screen.notifications.getLast());
        merges.abortNow(root);
        probe.check(pending().isEmpty() && read("t.txt").contains("MINE") && read("pic.bin").equals("x\0\1my own picture"), "aborting a merge in conflict: " + pending());

        // The same name added on both sides and a file deleted here that was edited there.
        write("new ğ.txt", "from here\n");
        probe.update(project, root);
        probe.add(project, root, dir + "/new ğ.txt");
        commit("a twin");
        String[] asked = {""};
        o = merges.mergeNow(root, new Merges.Source(Merges.Kind.MERGE, theirs), merge, merge, c -> {
            asked[0] = c.toString();
            return null;
        }, s -> {});
        probe.check(asked[0].contains("new ğ.txt") && o.running() == null && pending().isEmpty(), "asked about files added twice, stopped: " + asked[0]);
        o = merges.mergeNow(root, new Merges.Source(Merges.Kind.MERGE, theirs), merge, merge, c -> "src", s -> {});
        probe.check(read("new ğ.txt").equals("new\n") && o.running().open().size() == 1, "theirs was taken");
        merges.abortNow(root);
        probe.check(read("new ğ.txt").equals("from here\n") && pending().isEmpty(), "and taken back: " + pending());

        branches.switchNow(root, "/main", s -> {});
        probe.check(pending().isEmpty() && "/main".equals(Workspace.read(ws).branch()), "nothing is left at the end: " + pending());
    }

    void shelvesAndLabels() throws Exception {
        long now = System.currentTimeMillis();
        dir = "probe " + now;
        Files.createDirectories(ws.resolve(dir));
        write("t.txt", LINES);
        write("pic.bin", "x\0\1base");
        write("keep.txt", Probe.unique());
        write("old.txt", Probe.unique());
        write("gone.txt", Probe.unique());
        probe.update(project, root);
        probe.add(project, root, dir + "/t.txt", dir + "/pic.bin", dir + "/keep.txt", dir + "/old.txt", dir + "/gone.txt");
        commit("base");
        labels(now, loaded());
        shelves();
        shelveInConflict();
        probe.check(pending().isEmpty(), "nothing is left at the end: " + pending());
    }

    /** Shelved here, changed differently by a check-in, brought back. */
    private void shelveInConflict() throws Exception {
        write("t.txt", LINES.replace("b\n", "SHELVED\n"));
        write("pic.bin", "x\0\1shelved picture");
        probe.update(project, root);
        int id = merges.shelveNow(root, probe.changes(project, dir), "in conflict");
        probe.check(read("t.txt").equals(LINES) && read("pic.bin").equals("x\0\1base"), "a text and a picture are shelved");
        write("t.txt", LINES.replace("b\n", "MINE\n"));
        write("pic.bin", "x\0\1my own picture");
        probe.update(project, root);
        commit("the other side of the shelve");
        MergeOperations.Outcome o = merges.mergeNow(root, new Merges.Source(Merges.Kind.SHELVE, id), "Shelve " + id, "", c -> null, s -> {});
        probe.check(o.running() != null && o.running().open().size() == 1 && o.running().binary().size() == 1, "both are in conflict when it comes back: " + o);
        VirtualFile text = root.findFileByRelativePath(dir + "/t.txt"), picture = root.findFileByRelativePath(dir + "/pic.bin");
        probe.update(project, root);
        List<Change> pic = probe.changes(project, dir).stream().filter(c -> names(List.of(c)).contains("pic.bin")).toList();
        List<VcsException> early = vcs.getCheckinEnvironment().commit(pic, "too early", new CommitContext(), new HashSet<>());
        probe.check(pic.size() == 1 && early.size() == 1 && early.getFirst().getMessage().contains("still in conflict"), "the picture is not committed before it is decided: " + early);
        MergeData d = merges.provider().loadRevisions(text), p = merges.provider().loadRevisions(picture);
        probe.check(text(d.ORIGINAL).equals(LINES) && text(d.LAST).contains("SHELVED") && text(d.CURRENT).contains("MINE"), "the three versions of the text");
        probe.check(text(p.ORIGINAL).equals("x\0\1base") && text(p.LAST).equals("x\0\1shelved picture") && text(p.CURRENT).equals("x\0\1my own picture"), "the three versions of the picture");
        write("t.txt", LINES.replace("b\n", "BOTH\n"));
        Files.write(at("pic.bin"), p.LAST);
        Merges.Running r = merges.resolvedNow(root, List.of(text, picture));
        probe.check(r.resolved() && read("t.txt").contains("BOTH") && read("pic.bin").equals("x\0\1shelved picture"), "resolved as decided");
        merges.abortNow(root);
        probe.check(read("t.txt").contains("MINE") && read("pic.bin").equals("x\0\1my own picture") && merges.running(root) == null, "and taken out again");
        merges.deleteShelveNow(root, id);

        // Nothing but the picture: cm calls that a success.
        write("pic.bin", "x\0\1shelved alone");
        probe.update(project, root);
        id = merges.shelveNow(root, probe.changes(project, dir), "a picture");
        write("pic.bin", "x\0\1mine again");
        probe.update(project, root);
        commit("another picture");
        o = merges.mergeNow(root, new Merges.Source(Merges.Kind.SHELVE, id), "Shelve " + id, "", c -> null, s -> {});
        probe.check(o.running() != null && o.running().binary().size() == 1 && !o.running().resolved(), "a picture alone is in conflict too");
        merges.abortNow(root);
        merges.deleteShelveNow(root, id);
    }

    /** Someone else checks in on the branch this workspace is on, which then lags behind. */
    private int theirs(String mine, String other, String... files) throws Exception {
        branches.switchNow(root, other, s -> {});
        for (int i = 0; i < files.length; i += 2) if (files[i + 1] == null) Files.delete(at(files[i])); else write(files[i], files[i + 1]);
        probe.update(project, root);
        String[] added = java.util.stream.IntStream.range(0, files.length / 2).mapToObj(i -> files[2 * i]).filter(f -> f.startsWith("new")).map(f -> dir + "/" + f).toArray(String[]::new);
        if (added.length > 0) probe.add(project, root, added);
        commit("theirs");
        branches.switchNow(root, mine, s -> {});
        String repository = Workspace.read(ws).repository();
        int before = loaded();
        BranchProbe.cm("merge", "br:" + other + "@" + repository, "--to=br:" + mine + "@" + repository, "--merge", "-c=from someone else");
        int head = Integer.parseInt(BranchProbe.cm("find", "changeset", "where branch='" + mine + "' on repository '" + repository + "'", "--format={changesetid}", "--nototal").strip().lines().reduce((a, b) -> b).orElse("-1"));
        probe.check(loaded() == before && head > before, "the workspace is at cs:" + before + ", its branch at cs:" + head);
        return head;
    }

    void updates() throws Exception {
        long now = System.currentTimeMillis();
        dir = "probe " + now;
        Files.createDirectories(ws.resolve(dir));
        write("t.txt", LINES);
        write("pic.bin", "x\0\1base");
        write("again.txt", LINES);
        for (String f : List.of("keep.txt", "gone.txt", "hand.txt")) write(f, Probe.unique());
        probe.update(project, root);
        probe.add(project, root, dir + "/t.txt", dir + "/pic.bin", dir + "/again.txt", dir + "/keep.txt", dir + "/gone.txt", dir + "/hand.txt");
        commit("base");
        int base = loaded();
        String other = branches.createNow(root, "/main", "other " + now, base, false, s -> {}).branch(), mine = branch("mine ğ " + now, base);
        var updates = project.getService(com.byteplugins.plasticlog.UpdateOperations.class);
        int shelvesBefore = merges.shelves(root).size();
        javax.swing.JPanel frame = new javax.swing.JPanel();
        java.awt.Component over = com.intellij.openapi.actionSystem.UiDataProvider.wrapComponent(frame, sink -> sink.set(com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT, project));

        // Rider's own Update Project beside all kinds of local changes, one of them in a file that changed on the server too.
        int head = theirs(mine, other, "t.txt", LINES.replace("g\n", "THEIRS\n"), "again.txt", LINES.replace("g\n", "THEIRS\n"), "new ş.txt", "new\n", "pic.bin", "x\0\1theirs");
        perform("PlasticLog.Fetch", over);
        probe.check(said("on your branch to update to") && loaded() < head, "Fetch from the menu: " + screen.notifications);
        List<String> bar = shown("MainToolbarVCSGroup", over);
        probe.check(bar.contains("Update Project") && bar.stream().anyMatch(b -> b.endsWith(" \u21931")), "the main toolbar: " + bar);
        Method popup = Class.forName("com.byteplugins.plasticlog.BranchActions", true, MergeOperations.class.getClassLoader()).getDeclaredMethod("popup", Project.class);
        popup.setAccessible(true);
        List<String> menu = BranchProbe.expand((com.intellij.openapi.actionSystem.ActionGroup) BranchProbe.invoke(popup, null, project), over, "probe");
        probe.check(menu.subList(0, 3).equals(List.of("Update Project", "Fetch", "New Branch...")), "the branch button's list starts with " + menu.subList(0, 3));
        probe.check(shown("Vcs.MainMenu", over).contains("Update Project...") || shown("VcsGroups", over).stream().anyMatch(x -> x.startsWith("Update Project")), "Rider offers its own Update Project");
        write("t.txt", LINES.replace("a\n", "MINE\n"));
        write("keep.txt", "my edit\n");
        write("again.txt", LINES);
        write("added.txt", "added\n");
        probe.update(project, root);
        probe.add(project, root, dir + "/added.txt");
        clear();
        screen.press = "Shelve, Update and Merge";
        perform("PlasticLog.Update", over);
        probe.check(said("Your edits were merged in") && loaded() == head, "Update Project beside local changes: " + screen.dialogs + " " + screen.notifications);
        probe.check(screen.dialogs.size() == 1 && screen.dialogs.getFirst().contains("t.txt") && !screen.dialogs.getFirst().contains("again.txt"), "it asked about the one file only");
        probe.check(read("t.txt").equals(LINES.replace("a\n", "MINE\n").replace("g\n", "THEIRS\n")) && read("keep.txt").equals("my edit\n") && read("added.txt").equals("added\n") && read("new ş.txt").equals("new\n") && read("pic.bin").equals("x\0\1theirs") && read("again.txt").contains("THEIRS"), "the files have both sides");
        probe.check(VfsUtilCore.loadText(root.findFileByRelativePath(dir + "/again.txt")).contains("THEIRS"), "Rider sees it without being told");
        probe.check(merges.running(root) == null && merges.shelves(root).size() == shelvesBefore, "no merge and no shelve is left over");
        probe.check(BranchProbe.within(15, () -> names(ChangeListManager.getInstance(project).getDefaultChangeList()).equals(List.of("added.txt", "keep.txt", "t.txt"))), "they are ordinary local changes: " + names(ChangeListManager.getInstance(project).getDefaultChangeList()));
        probe.check(!shown("MainToolbarVCSGroup", over).toString().contains("\u2193"), "nothing is incoming any more");
        perform("PlasticLog.Update", over);
        probe.check(said("Everything is up to date"), "a second time: " + screen.notifications);
        BranchProbe.cm("undo", at("t.txt").toString(), at("keep.txt").toString(), at("added.txt").toString());
        Files.delete(at("added.txt"));

        // What cannot be kept.
        head = theirs(mine, other, "gone.txt", null, "new 2.txt", "theirs\n", "keep.txt", "theirs\n");
        int at = loaded();
        write("gone.txt", "edited\n");
        write("new 2.txt", "private\n");
        Files.delete(at("hand.txt"));
        write("keep.txt", "my edit\n");
        com.byteplugins.plasticlog.UpdateOperations.Outcome o = updates.updateNow(root, f -> true, s -> {});
        probe.check(o.obstacles().size() == 3 && loaded() == at && read("gone.txt").equals("edited\n") && read("new 2.txt").equals("private\n") && !Files.exists(at("hand.txt")) && read("keep.txt").equals("my edit\n"), "refused, nothing was touched: " + o.obstacles());
        BranchProbe.cm("undo", at("gone.txt").toString(), at("hand.txt").toString());
        Files.delete(at("new 2.txt"));
        o = updates.updateNow(root, f -> false, s -> {});
        probe.check(o.declined() && loaded() == at && read("keep.txt").equals("my edit\n") && merges.shelves(root).size() == shelvesBefore, "declined, nothing was touched");
        BranchProbe.cm("undo", at("keep.txt").toString());
        o = updates.updateNow(root, f -> false, s -> {});
        probe.check(o.to() == head && o.back() == null && !Files.exists(at("gone.txt")) && loaded() == head, "without local changes nobody is asked: " + o);

        // The update breaks off after the edits were set aside: something is saved in the meantime.
        head = theirs(mine, other, "t.txt", read("t.txt").replace("g\n", "G\n").replace("THEIRS\n", "G\n"), "again.txt", "late\n");
        int still = loaded();
        write("t.txt", read("t.txt").replace("a\n", "MINE\n"));
        String edited = read("t.txt"), said = "";
        try {
            updates.updateNow(root, f -> {
                try {
                    write("again.txt", "saved meanwhile\n");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                return f.size() == 1;
            }, s -> {});
        } catch (VcsException e) {
            said = e.getMessage();
        }
        probe.check(said.contains("detected conflicts") && loaded() == still, "an update that breaks off: " + said);
        probe.check(read("t.txt").equals(edited) && read("again.txt").equals("saved meanwhile\n") && merges.shelves(root).size() == shelvesBefore && merges.running(root) == null, "the edits are back, no shelve and no merge is left over");
        probe.update(project, root);
        int byHand = merges.shelveNow(root, probe.changes(project, dir), "while behind");
        probe.check(!read("t.txt").equals(edited), "shelved while the workspace is behind");
        var back = merges.mergeNow(root, new Merges.Source(Merges.Kind.SHELVE, byHand), "Shelve " + byHand, "", c -> null, s -> {});
        probe.check(back.running() != null && back.running().resolved() && read("t.txt").equals(edited) && loaded() == still, "and brought back by hand: " + back.obstacles() + back.said());
        merges.abortNow(root);
        merges.deleteShelveNow(root, byHand);
        updates.updateNow(root, f -> false, s -> {});
        probe.check(loaded() == head && pending().isEmpty(), "then the update works: " + pending());

        // The same place changed on both sides.
        head = theirs(mine, other, "t.txt", LINES.replace("b\n", "SERVER\n"), "pic.bin", "x\0\1server picture");
        write("t.txt", read("t.txt").replace("b\n", "HERE\n"));
        write("pic.bin", "x\0\1my picture");
        o = updates.updateNow(root, f -> f.size() == 2, s -> {});
        probe.check(loaded() == head && o.back() != null && o.back().open().size() == 1 && o.back().binary().size() == 1, "updated, two files in conflict: " + o.back());
        probe.check(merges.shelves(root).size() == shelvesBefore + 1, "the shelve is kept meanwhile");
        VirtualFile text = root.findFileByRelativePath(dir + "/t.txt"), picture = root.findFileByRelativePath(dir + "/pic.bin");
        MergeData d = merges.provider().loadRevisions(text), p = merges.provider().loadRevisions(picture);
        probe.check(text(d.CURRENT).contains("SERVER") && text(d.LAST).contains("HERE") && text(p.CURRENT).contains("server") && text(p.LAST).contains("my picture"), "both versions of both files");
        write("t.txt", LINES.replace("b\n", "BOTH\n"));
        Files.write(at("pic.bin"), p.LAST);
        probe.check(merges.resolvedNow(root, List.of(text, picture)).resolved(), "resolved");
        probe.update(project, root);
        commit("both");
        probe.check(merges.running(root) == null && read("t.txt").contains("BOTH") && read("pic.bin").contains("my picture"), "and committed");
        merges.deleteShelveNow(root, merges.shelves(root).getFirst().id());
        branches.switchNow(root, "/main", s -> {});
        probe.check(pending().isEmpty(), "nothing is left at the end: " + pending());
    }

    /** The menu items themselves, over Rider's own Log table and list of changes. */
    void menus() throws Exception {
        long now = System.currentTimeMillis();
        dir = "probe " + now;
        Files.createDirectories(ws.resolve(dir));
        write("t.txt", LINES);
        write("keep.txt", Probe.unique());
        probe.update(project, root);
        probe.add(project, root, dir + "/t.txt", dir + "/keep.txt");
        commit("base");
        int base = loaded();
        branch("source " + now, base);
        write("t.txt", LINES.replace("b\n", "THEIRS\n"));
        probe.update(project, root);
        commit("theirs");
        int theirs = loaded();
        branches.switchNow(root, "/main", s -> {});

        var table = log(theirs);
        List<String> menu = shown("Vcs.Log.ContextMenu", table);
        probe.check(menu.containsAll(List.of("Cherry-Pick", "Revert Changeset", "New Label...", "New Branch from This Changeset...")), "the menu of a commit: " + menu);
        List<String> main = shown("Plastic.Menu", table);
        probe.check(main.contains("Shelves on Server...") && main.contains("-Resolve Conflicts...") && main.contains("-Abort Merge..."), "the Unity Version Control menu without a merge: " + main);

        // Rider's own Cherry-Pick, clean, taken back through the menu.
        perform("Vcs.CherryPick", table);
        probe.check(said("not committed yet") && read("t.txt").contains("THEIRS"), "Cherry-Pick from the menu: " + screen.notifications);
        String wanted = merges.running(root).title();
        probe.check(wanted.startsWith("Cherry-pick cs:" + theirs), "it is called " + wanted);
        probe.check(shown("Plastic.Menu", table).contains("Abort Merge..."), "now it can be aborted");
        screen.press = "Abort Merge";
        perform("PlasticLog.AbortMerge", table);
        probe.check(said("Took back") && read("t.txt").equals(LINES) && pending().isEmpty(), "Abort Merge from the menu: " + screen.dialogs);

        // The same with a conflict.
        write("t.txt", LINES.replace("b\n", "MINE\n"));
        probe.update(project, root);
        commit("mine");
        int mine = loaded();
        perform("Vcs.CherryPick", table);
        probe.check(said("still in conflict") && screen.dialogs.stream().anyMatch(x -> x.contains("Conflicts")), "Cherry-Pick with a conflict opens Rider's window: " + screen.dialogs);
        probe.check(shown("Plastic.Menu", table).contains("Resolve Conflicts..."), "now there is something to resolve");
        perform("PlasticLog.ResolveConflicts", table);
        probe.check(said("still in conflict") && screen.dialogs.stream().anyMatch(x -> x.contains("Conflicts")), "Resolve Conflicts opens it again: " + screen.dialogs);
        merges.abortNow(root);

        table = log(mine);
        perform("PlasticLog.Revert", table);
        probe.check(said("not committed yet") && read("t.txt").equals(LINES), "Revert Changeset from the menu: " + screen.notifications);
        merges.abortNow(root);

        String label = "menü " + now;
        screen.type = label;
        screen.press = "OK";
        perform("PlasticLog.NewLabel", table);
        probe.check(BranchProbe.within(15, () -> {
            try {
                return BranchProbe.cm("find", "label", "where name = '" + label + "' on repository '" + Workspace.read(ws).repository() + "'", "--format={changeset}", "--nototal").strip().equals(String.valueOf(mine));
            } catch (Exception e) {
                return false;
            }
        }), "New Label from the menu: " + screen.dialogs);

        // Rider's list of changes, as in the Commit tab.
        write("keep.txt", "to be shelved\n");
        probe.update(project, root);
        com.intellij.openapi.vcs.changes.ui.ChangesListView[] list = {null};
        ApplicationManager.getApplication().invokeAndWait(() -> {
            list[0] = new com.intellij.openapi.vcs.changes.ui.ChangesListView(project, false) {};
            var model = com.intellij.openapi.vcs.changes.ui.TreeModelBuilder.buildFromChangeLists(project, com.intellij.openapi.vcs.changes.ui.NoneChangesGroupingFactory.INSTANCE, ChangeListManager.getInstance(project).getChangeLists());
            list[0].updateTreeModel(model, com.intellij.openapi.vcs.changes.ui.ChangesTree.ALWAYS_KEEP);
            list[0].setSelectedChanges(probe.changes(project, dir));
            com.intellij.openapi.actionSystem.UiDataProvider.wrapComponent(list[0], sink -> sink.set(com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT, project));
        });
        probe.check(shown("ChangesViewPopupMenu", list[0]).contains("Shelve on Server..."), "the menu of a change");
        int before = merges.shelves(root).size();
        screen.type = "from the menu";
        screen.press = "OK";
        perform("PlasticLog.Shelve", list[0]);
        probe.check(said("Shelved as number") && pending().isEmpty() && merges.shelves(root).size() == before + 1, "Shelve on Server from the menu: " + screen.dialogs + screen.notifications);
        int id = merges.shelves(root).getFirst().id();
        Method popup = Class.forName("com.byteplugins.plasticlog.MergeActions", true, MergeOperations.class.getClassLoader()).getDeclaredMethod("popup", Project.class);
        popup.setAccessible(true);
        var group = (com.intellij.openapi.actionSystem.DefaultActionGroup) BranchProbe.invoke(popup, null, project);
        var newest = (com.intellij.openapi.actionSystem.DefaultActionGroup) group.getChildActionsOrStubs()[0];
        probe.check(newest.getTemplatePresentation().getText().contains("from the menu"), "the list of shelves starts with " + newest.getTemplatePresentation().getText());
        clear();
        perform(newest.getChildActionsOrStubs()[0], table);
        probe.check(said("not committed yet") && read("keep.txt").equals("to be shelved\n"), "Bring Back from the list: " + screen.notifications);
        merges.abortNow(root);
        merges.deleteShelveNow(root, id);

        halfway(theirs);
        probe.check(pending().isEmpty() && merges.running(root) == null, "nothing is left at the end: " + pending());
    }

    /** cm that dies in the middle of a merge: it does so when its settings do not name a server. */
    private void halfway(int theirs) throws Exception {
        BranchProbe.cm("undo", at("t.txt").toString());
        Method file = MergeOperations.class.getDeclaredMethod("file", VirtualFile.class, String.class);
        file.setAccessible(true);
        Path notes = (Path) file.invoke(null, root, ".txt"), broken = notes.resolveSibling("broken.conf");
        Files.createDirectories(notes.getParent());
        Files.writeString(broken, "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<ClientConfigData>\n  <MergeWithPendingChanges>yes</MergeWithPendingChanges>\n</ClientConfigData>\n");
        var source = new Merges.Source(Merges.Kind.CHERRY_PICK, theirs);
        String t = "/" + dir + "/t.txt";
        new Merges.Running(source, "Halfway", "", true, false, java.util.Set.of(t), List.of(), java.util.Set.of(), java.util.Set.of()).save(notes);
        Process p = new ProcessBuilder("cm", "merge", "cs:" + theirs + "@" + Workspace.read(ws).repository(), "--merge", "--cherrypicking", "--machinereadable", "--conflict-markers", "--clientconf=" + broken).directory(ws.toFile()).redirectErrorStream(true).start();
        p.getOutputStream().close();
        String output = text(p.getInputStream().readAllBytes()).strip();
        Files.delete(broken);
        probe.check(p.waitFor() != 0 && !pending().isEmpty(), "cm broke off and left something: " + output + " " + pending());
        probe.check(merges.running(root) != null, "the plugin knows about it");
        merges.abortNow(root);
        probe.check(pending().isEmpty() && read("t.txt").contains("MINE"), "and takes it back");
    }

    /** A Log with this changeset selected. Rider does not bring a Log up to date that is not on screen, so each time it is a new one. */
    private com.intellij.vcs.log.ui.table.VcsLogGraphTable log(int changeset) throws Exception {
        var log = com.intellij.vcs.log.impl.VcsProjectLog.getInstance(project);
        var manager = (com.intellij.vcs.log.impl.VcsLogManager) kotlinx.coroutines.BuildersKt.runBlocking(kotlin.coroutines.EmptyCoroutineContext.INSTANCE, (scope, c) -> log.init(true, c));
        var data = manager.getDataManager();
        probe.check(BranchProbe.within(20, () -> !data.isRefreshInProgress().getValue() && data.getGraphData().getPermanentGraph().getAllCommits().stream()
                .anyMatch(c -> com.byteplugins.plasticlog.core.Changeset.idOf(data.getCommitId(c.getId()).getHash().asString()) == changeset)), "the Log knows cs:" + changeset + " without being told");
        com.intellij.vcs.log.ui.MainVcsLogUi[] ui = {null};
        ApplicationManager.getApplication().invokeAndWait(() -> {
            ui[0] = manager.createLogUi("probe " + changeset, com.intellij.vcs.log.visible.filters.VcsLogFilterObject.collection());
            ui[0].getRefresher().setValid(true, true);
            // The tool window around it does this in Rider.
            com.intellij.openapi.actionSystem.UiDataProvider.wrapComponent(new com.intellij.vcs.log.ui.VcsLogPanel(manager, ui[0]), sink -> sink.set(com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT, project));
        });
        var table = ui[0].getTable();
        probe.check(BranchProbe.within(20, () -> row(table, changeset) >= 0), "cs:" + changeset + " is a row of the Log");
        select(table, changeset);
        return table;
    }

    private static int row(com.intellij.vcs.log.ui.table.VcsLogGraphTable table, int changeset) {
        int[] found = {-1};
        ApplicationManager.getApplication().invokeAndWait(() -> {
            for (int i = 0; i < Math.min(table.getRowCount(), 30); i++) {
                var commits = table.getModel().createSelection(new int[]{i}).getCommits();
                if (!commits.isEmpty() && com.byteplugins.plasticlog.core.Changeset.idOf(commits.getFirst().getHash().asString()) == changeset) found[0] = i;
            }
        });
        return found[0];
    }

    private static void select(com.intellij.vcs.log.ui.table.VcsLogGraphTable table, int changeset) throws Exception {
        int row = row(table, changeset);
        ApplicationManager.getApplication().invokeAndWait(() -> table.getSelectionModel().setSelectionInterval(row, row));
        // The details of the commit are loaded after that; Cherry-Pick needs them.
        Thread.sleep(1000);
    }

    private static List<String> shown(String group, java.awt.Component over) {
        return BranchProbe.expand((com.intellij.openapi.actionSystem.ActionGroup) ActionManager.getInstance().getAction(group), over, group);
    }

    private void perform(String action, java.awt.Component over) {
        clear();
        perform(ActionManager.getInstance().getAction(action), over);
    }

    private static void perform(com.intellij.openapi.actionSystem.AnAction a, java.awt.Component over) {
        ApplicationManager.getApplication().invokeAndWait(() -> {
            var context = com.intellij.openapi.actionSystem.impl.Utils.createAsyncDataContext(over);
            a.actionPerformed(com.intellij.openapi.actionSystem.AnActionEvent.createEvent(a, context, a.getTemplatePresentation().clone(), "probe", com.intellij.openapi.actionSystem.ActionUiKind.POPUP, null));
        });
    }

    private void clear() {
        screen.dialogs.clear();
        screen.notifications.clear();
    }

    private boolean said(String part) throws Exception {
        return BranchProbe.within(20, () -> screen.notifications.stream().anyMatch(n -> n.contains(part)));
    }

    private void labels(long now, int changeset) throws Exception {
        String label = "etiket ş " + now;
        merges.labelNow(root, label, changeset);
        String said = "";
        try {
            merges.labelNow(root, label, changeset - 1);
        } catch (VcsException e) {
            said = e.getMessage();
        }
        String on = BranchProbe.cm("find", "label", "where name = '" + label + "' on repository '" + Workspace.read(ws).repository() + "'", "--format={changeset}", "--nototal").strip();
        probe.check(said.contains("already a label") && on.equals(String.valueOf(changeset)), "a label, and the same one again is refused: " + said + ", it is on " + on);
    }

    private void shelves() throws Exception {
        String before = read("keep.txt");
        write("keep.txt", "shelved\n");
        write("add ü.txt", "also shelved\n");
        write("t.txt", "stays here\n");
        write("private.txt", "nobody's\n");
        Files.move(at("old.txt"), at("yeni ı.txt"));
        Files.delete(at("gone.txt"));
        probe.update(project, root);
        probe.add(project, root, dir + "/add ü.txt");
        List<Change> chosen = probe.changes(project, dir).stream().filter(c -> !names(List.of(c)).contains("t.txt")).toList();
        int id = merges.shelveNow(root, chosen, "raf ığ");
        probe.check(read("keep.txt").equals(before) && !Files.exists(at("add ü.txt")) && read("t.txt").equals("stays here\n") && Files.exists(at("private.txt")) && Files.exists(at("old.txt")) && !Files.exists(at("yeni ı.txt")) && Files.exists(at("gone.txt")) && chosen.size() == 4, "shelving takes out only what was chosen, " + names(chosen));
        Shelves.Shelve mine = merges.shelves(root).getFirst();
        probe.check(mine.id() == id && mine.comment().equals("raf ığ"), "it is in the list: " + mine);
        // Changed here meanwhile: must not be overwritten.
        write("keep.txt", "newer\n");
        MergeOperations.Outcome o = merges.mergeNow(root, new Merges.Source(Merges.Kind.SHELVE, id), "Shelve " + id, "", c -> null, s -> {});
        probe.check(o.running() == null && o.obstacles().size() == 1 && read("keep.txt").equals("newer\n"), "not over a newer edit: " + o.obstacles());
        BranchProbe.cm("undo", at("keep.txt").toString());
        o = merges.mergeNow(root, new Merges.Source(Merges.Kind.SHELVE, id), "Shelve " + id, "", c -> null, s -> {});
        probe.check(o.running() != null && o.running().resolved() && read("keep.txt").equals("shelved\n") && read("add ü.txt").equals("also shelved\n") && read("t.txt").equals("stays here\n") && Files.exists(at("yeni ı.txt")) && !Files.exists(at("old.txt")) && !Files.exists(at("gone.txt")), "brought back beside an edit: " + o.obstacles() + o.said());
        merges.abortNow(root);
        probe.check(read("keep.txt").equals(before) && read("t.txt").equals("stays here\n") && Files.exists(at("old.txt")) && Files.exists(at("gone.txt")) && !Files.exists(at("yeni ı.txt")) && !Files.exists(at("add ü.txt")), "and taken out again: " + pending());
        merges.deleteShelveNow(root, id);
        probe.check(merges.shelves(root).stream().noneMatch(s -> s.id() == id), "deleted from the server");
        BranchProbe.cm("undo", at("t.txt").toString());
        for (String f : List.of("add ü.txt", "private.txt")) Files.deleteIfExists(at(f));
    }

    private String branch(String name, int base) throws Exception {
        String branch = branches.createNow(root, "/main", name, base, true, s -> {}).branch();
        probe.check(branch != null && branch.equals(Workspace.read(ws).branch()), "on the new branch " + branch);
        return branch;
    }

    private void commit(String message) throws Exception {
        for (int i = 0; i < 5 && probe.changes(project, dir).isEmpty(); i++) {
            probe.note("Rider listed no change yet although there are " + pending().size() + "; asked again");
            probe.update(project, root);
        }
        probe.check(probe.checkin(project, vcs, probe.changes(project, dir), message).isEmpty(), "committed: " + message);
    }

    private int loaded() throws Exception {
        return Workspace.read(ws).changeset();
    }

    private boolean link(int from, int to, String type) throws Exception {
        return BranchProbe.cm("find", "merge", "where dstchangeset = " + to + " on repository '" + Workspace.read(ws).repository() + "'", "--format={srcchangeset} {type}", "--nototal").lines().anyMatch((from + " " + type)::equals);
    }

    private List<String> pending() throws Exception {
        return BranchProbe.cm("status", ws.toString(), "--short", "--added", "--checkout", "--changed", "--deleted", "--localdeleted", "--moved", "--localmoved", "--copied", "--replaced").lines().filter(l -> l.contains(dir)).toList();
    }

    /** The change list fills a moment after the merge. */
    private LocalChangeList list(String name, int size) throws Exception {
        ChangeListManager lists = ChangeListManager.getInstance(project);
        BranchProbe.within(15, () -> lists.findChangeList(name) != null && lists.findChangeList(name).getChanges().size() >= size);
        return lists.findChangeList(name);
    }

    private static List<String> names(LocalChangeList list) {
        return list == null ? List.of("no such list") : names(list.getChanges());
    }

    private static List<String> names(java.util.Collection<Change> changes) {
        return changes.stream().map(c -> (c.getAfterRevision() != null ? c.getAfterRevision() : c.getBeforeRevision()).getFile().getName()).sorted().toList();
    }

    private Path at(String name) {
        return ws.resolve(dir).resolve(name);
    }

    private void write(String name, String content) throws Exception {
        Files.write(at(name), content.getBytes(StandardCharsets.UTF_8));
    }

    private String read(String name) throws Exception {
        return Files.exists(at(name)) ? text(Files.readAllBytes(at(name))) : "(no such file)";
    }

    private static String text(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }
}
