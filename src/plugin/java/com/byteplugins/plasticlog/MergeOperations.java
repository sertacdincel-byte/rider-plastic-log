package com.byteplugins.plasticlog;

import com.byteplugins.plasticlog.core.Branches;
import com.byteplugins.plasticlog.core.Changeset;
import com.byteplugins.plasticlog.core.Checkin;
import com.byteplugins.plasticlog.core.Cm;
import com.byteplugins.plasticlog.core.CmException;
import com.byteplugins.plasticlog.core.Labels;
import com.byteplugins.plasticlog.core.Merges;
import com.byteplugins.plasticlog.core.Shelves;
import com.byteplugins.plasticlog.core.Snapshot;
import com.byteplugins.plasticlog.core.Workspace;
import com.intellij.notification.NotificationAction;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vcs.AbstractVcsHelper;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.VcsNotifier;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangeListManager;
import com.intellij.openapi.vcs.changes.LocalChangeList;
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager;
import com.intellij.openapi.vcs.changes.VcsFreezingProcess;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** Merge, cherry-pick, revert and shelves. Everything ends as local changes in a change list of its own; only the user checks in. */
@Service(Service.Level.PROJECT)
public final class MergeOperations {
    /**
     * {@code obstacles}: why nothing was changed, one line for each file. {@code running}: null when nothing was changed.
     * {@code said}: the reason when there was nothing to do.
     */
    public record Outcome(Merges.Running running, List<String> obstacles, String said) {}

    private static final String ID = "plasticlog.merge";

    private final Project project;
    private final LogRepositories repositories;

    public MergeOperations(Project project) {
        this.project = project;
        this.repositories = project.getService(LogRepositories.class);
    }

    static MergeOperations of(Project project) {
        return project.getService(MergeOperations.class);
    }

    private static Cm cm() {
        return LogRepositories.Root.cm();
    }

    private static Path file(VirtualFile root, String ending) {
        return Path.of(PathManager.getSystemPath(), "plastic-log", "merges", UUID.nameUUIDFromBytes(root.getPath().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)) + ending);
    }

    /** Whether there may be something to resolve or to take back. */
    boolean maybeRunning(VirtualFile root) {
        return Files.isRegularFile(file(root, ".txt"));
    }

    /** As it was noted down last; it may be over meanwhile. */
    static Merges.Running noted(VirtualFile root) {
        return Merges.Running.load(file(root, ".txt"));
    }

    /** Null when nothing is in conflict. */
    static Merges.Running conflicts(VirtualFile root) {
        Merges.Running r = noted(root);
        if (r == null || r.resolved()) return null;
        r = r.now(Path.of(root.getPath()));
        return r.resolved() ? null : r;
    }

    /** cm itself only refuses some of them. */
    void refuseConflicts(Collection<String> paths) throws VcsException {
        for (VirtualFile root : BranchOperations.of(project).roots()) {
            Merges.Running r = conflicts(root);
            if (r == null) continue;
            Set<String> left = new HashSet<>(r.open());
            left.addAll(r.binary());
            for (String p : paths)
                if (p.startsWith(root.getPath() + "/") && left.contains(server(root, p, r))) throw new VcsException(p.substring(root.getPath().length() + 1) + " is still in conflict. Choose \"Resolve Conflicts\" in the Unity Version Control menu first.");
        }
    }

    /** Null when it was checked in or taken back meanwhile. Not on the UI thread. */
    public Merges.Running running(VirtualFile root) throws VcsException {
        Merges.Running r = noted(root);
        if (r == null) return null;
        try {
            if (!Merges.part(r, Branches.pending(cm(), Path.of(root.getPath()))).isEmpty()) return r.now(Path.of(root.getPath()));
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
        forget(root);
        return null;
    }

    private static void forget(VirtualFile root) {
        try {
            Files.deleteIfExists(file(root, ".txt"));
            Files.deleteIfExists(file(root, ".conf"));
        } catch (IOException e) {
            // Noticed the next time: nothing of it is pending any more.
        }
    }

    void checkedIn(Collection<VirtualFile> roots) {
        for (VirtualFile root : roots) {
            try {
                if (maybeRunning(root)) running(root);
            } catch (VcsException e) {
                // The check-in itself went well.
            }
        }
    }

    /** cm refuses to merge while anything else is changed; Git does not, and what would collide was sorted out before. */
    private static Path settings(VirtualFile root, boolean edits) throws CmException {
        if (!edits) return null;
        Path target = file(root, ".conf");
        try {
            Path own = Merges.ownSettings();
            Files.createDirectories(target.getParent());
            Files.writeString(target, Merges.settings(Files.isRegularFile(own) ? Files.readString(own, StandardCharsets.UTF_8).replace("\uFEFF", "") : ""), StandardCharsets.UTF_8);
            return target;
        } catch (IOException e) {
            throw new CmException("Cannot write the settings for the merge", e);
        }
    }

    /**
     * Not on the UI thread. {@code title} names the change list, {@code comment} is offered for the check-in.
     * Without a comment the changes stay in the default change list.
     * {@code choose}: gets the structure conflicts, answers src, dst or null to stop.
     */
    public Outcome mergeNow(VirtualFile root, Merges.Source source, String title, String comment, java.util.function.Function<List<String>, String> choose, Consumer<String> progress) throws VcsException {
        LogRepositories.Root r = repositories.root(root);
        try {
            Snapshot s = r.snapshot(0);
            Workspace w = r.workspaceNow();
            Path path = r.path();
            if (w.branch() == null) throw new VcsException("The workspace is not on a branch. Switch to the branch that should get the changes.");
            // Shelved edits have to come back even when an update did not work out.
            if (source.kind() != Merges.Kind.SHELVE && w.changeset() >= 0 && s.branches.getOrDefault(w.branch(), -1) > w.changeset()) throw new VcsException("There are newer changesets on " + w.branch() + ". Run Update Project first.");
            List<Branches.Pending> pending = Branches.pending(cm(), path);
            Merges.Running before = running(root);
            if (before != null && !before.resolved()) throw new VcsException("\"" + before.title() + "\" still has conflicts. Resolve or abort it first.");
            if (pending.stream().anyMatch(Branches.Pending::merged)) throw new VcsException("There is a merge that is not committed yet. Commit or abort it first.");

            boolean edits = pending.stream().anyMatch(p -> !p.kind().equals("PR"));
            Path settings = settings(root, edits);
            Merges.Report preview = Merges.preview(cm(), path, w.repository(), source, settings);
            if (preview.nothing()) return new Outcome(null, List.of(), preview.already() ? w.branch() + " already has these changes. Plastic does not bring them in a second time, even if they were taken back since." : "There is nothing to bring into " + w.branch() + ".");
            Set<String> touched = new HashSet<>();
            preview.touched().forEach(t -> touched.add(t.toLowerCase(Locale.ROOT)));
            Set<String> same = Branches.same(cm(), path, w.repository(), w.changeset(), pending.stream().filter(p -> p.kind().equals("CH") && !p.directory() && touched.contains(p.path().toLowerCase(Locale.ROOT))).toList());
            List<String> obstacles = Merges.obstacles(path, preview, pending, same);
            if (!obstacles.isEmpty()) return new Outcome(null, obstacles, "");
            String choice = preview.structure().isEmpty() ? "" : choose.apply(preview.structure());
            if (choice == null) return new Outcome(null, List.of(), "Nothing was changed.");

            Set<String> unsaid = Merges.unsaid(cm(), w.repository(), source, preview.conflicts());
            // Noted down first: if cm breaks off halfway, this is what can be taken back.
            Merges.Running[] running = {new Merges.Running(source, title, choice, edits, false, preview.touched(), preview.conflicts(), Set.of(), unsaid)};
            running[0].save(file(root, ".txt"));
            CmException[] failure = {null};
            new VcsFreezingProcess(project, title, () -> {
                try {
                    Merges.Report done = Merges.merge(cm(), path, w.repository(), source, choice, settings, progress);
                    Set<String> all = new LinkedHashSet<>(preview.touched());
                    all.addAll(done.touched());
                    Set<String> binary = new LinkedHashSet<>(done.binary());
                    binary.addAll(unsaid);
                    running[0] = new Merges.Running(source, title, choice, edits, !done.binary().isEmpty(), all, done.conflicts(), done.open(), binary);
                    running[0].save(file(root, ".txt"));
                } catch (CmException e) {
                    failure[0] = e;
                } finally {
                    BranchOperations.refreshPaths(root, running[0].touched());
                }
            }).execute();
            VcsDirtyScopeManager.getInstance(project).markEverythingDirty();
            if (failure[0] != null) {
                boolean halfway = running(root) != null;
                throw new VcsException(failure[0].getMessage() + (halfway ? "\nPlastic stopped halfway. \"Abort Merge\" in the Unity Version Control menu takes back what it did." : ""), failure[0]);
            }
            if (comment != null) collect(running[0].touched(), root, title, comment);
            return new Outcome(running[0], List.of(), "");
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
    }

    /** As Git does for a cherry-pick: a change list of its own whose comment the Commit tab offers. */
    private void collect(Set<String> touched, VirtualFile root, String title, String comment) {
        ChangeListManager lists = ChangeListManager.getInstance(project);
        Set<String> paths = new HashSet<>();
        for (String t : touched) paths.add((root.getPath() + t).toLowerCase(Locale.ROOT));
        lists.invokeAfterUpdate(false, () -> {
            if (!lists.areChangeListsEnabled()) return;
            List<Change> mine = lists.getAllChanges().stream().filter(c -> paths(c).stream().anyMatch(p -> paths.contains(p.toLowerCase(Locale.ROOT)))).toList();
            if (mine.isEmpty()) return;
            String name = title.length() > 100 ? title.substring(0, 100) + "..." : title;
            LocalChangeList list = lists.findChangeList(name);
            if (list == null) list = lists.addChangeList(name, comment);
            lists.moveChangesTo(list, mine.toArray(Change[]::new));
        });
    }

    private static List<String> paths(Change c) {
        List<String> out = new ArrayList<>();
        if (c.getBeforeRevision() != null) out.add(c.getBeforeRevision().getFile().getPath());
        if (c.getAfterRevision() != null) out.add(c.getAfterRevision().getFile().getPath());
        return out;
    }

    /** Asks and reports on screen. */
    void merge(VirtualFile root, Merges.Source source, String title, String comment) {
        BranchOperations.of(project).inBackground(title, indicator -> {
            Outcome o = mergeNow(root, source, title, comment, this::choose, indicator::setText2);
            if (!o.obstacles.isEmpty()) later(() -> BranchOperations.of(project).blocked("Cannot do this yet", "These local changes collide with \"" + title + "\":", o.obstacles, false));
            else if (o.running == null) VcsNotifier.getInstance(project).notifyMinorWarning(ID, title, BranchOperations.escape(o.said));
            else if (!o.running.resolved()) later(() -> resolve(root));
            else done(root, title);
        });
    }

    private void done(VirtualFile root, String title) {
        VcsNotifier.getInstance(project).notifySuccess(ID, title, "The changes are in the workspace, not committed yet.").addAction(NotificationAction.createSimple("Open Commit Tab", () -> BranchOperations.of(project).openCommitTab()));
    }

    private String choose(List<String> conflicts) {
        int[] answer = {2};
        int shown = Math.min(conflicts.size(), 12);
        ApplicationManager.getApplication().invokeAndWait(() -> answer[0] = Messages.showDialog(project, "Files were added, deleted or moved differently on both sides:\n\n" + String.join("\n", conflicts.subList(0, shown)) + (conflicts.size() > shown ? "\n... and " + (conflicts.size() - shown) + " more" : "")
                + "\n\nThe answer goes for all of them. The contents of files that were edited on both sides come after this.", "Conflicting Files", new String[]{"Keep Mine", "Take Theirs", Messages.getCancelButton()}, 0, Messages.getWarningIcon()));
        return answer[0] == 0 ? "dst" : answer[0] == 1 ? "src" : null;
    }

    private void later(Runnable r) {
        ApplicationManager.getApplication().invokeLater(r, project.getDisposed());
    }

    /** Rider's own merge windows. On the UI thread. */
    void resolve(VirtualFile root) {
        BranchOperations.of(project).inBackground("Reading conflicts", indicator -> {
            Merges.Running r = running(root);
            if (r == null) {
                VcsNotifier.getInstance(project).notifyMinorWarning(ID, "Resolve Conflicts", "There is no merge in the workspace.");
                return;
            }
            Set<String> left = new LinkedHashSet<>(r.open());
            left.addAll(r.binary());
            List<VirtualFile> files = new ArrayList<>();
            for (String p : left) {
                VirtualFile f = LocalFileSystem.getInstance().refreshAndFindFileByPath(root.getPath() + p);
                if (f != null) files.add(f);
            }
            later(() -> {
                Collection<VirtualFile> processed = files.isEmpty() ? List.of() : AbstractVcsHelper.getInstance(project).showMergeDialog(files, provider());
                FileDocumentManager.getInstance().saveAllDocuments();
                BranchOperations.of(project).inBackground("Finishing " + r.title(), i -> {
                    Merges.Running now = resolvedNow(root, processed);
                    if (now == null) return;
                    if (now.resolved()) {
                        done(root, now.title());
                        return;
                    }
                    int open = now.open().size() + now.binary().size();
                    VcsNotifier.getInstance(project).notifyWarning(ID, now.title(), open + (open == 1 ? " file is" : " files are") + " still in conflict. Plastic does not commit before that is resolved.",
                            NotificationAction.createSimpleExpiring("Resolve...", () -> resolve(root)), NotificationAction.createSimpleExpiring("Abort Merge", () -> abort(root)));
                });
            });
        });
    }

    public PlasticMergeProvider provider() {
        return new PlasticMergeProvider(project, false);
    }

    /** One file at a time, from a window that Rider opened. */
    void resolved(VirtualFile root, VirtualFile file) {
        later(() -> BranchOperations.of(project).inBackground("Finishing " + file.getName(), indicator -> {
            Merges.Running now = resolvedNow(root, List.of(file));
            if (now != null && now.resolved()) done(root, now.title());
        }));
    }

    /** {@code files}: those whose content is decided now. Not on the UI thread. */
    public synchronized Merges.Running resolvedNow(VirtualFile root, Collection<VirtualFile> files) throws VcsException {
        Merges.Running r = running(root);
        if (r == null) return null;
        for (VirtualFile f : files) r = r.without(server(root, f.getPath(), r));
        try {
            r.save(file(root, ".txt"));
            if (r.resolved() && r.left()) {
                try {
                    Merges.finish(cm(), Path.of(root.getPath()), repositories.root(root).workspaceNow().repository(), r, settings(root, r.edits()));
                } finally {
                    BranchOperations.refreshPaths(root, r.touched());
                }
            }
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
        VcsDirtyScopeManager.getInstance(project).markEverythingDirty();
        return r;
    }

    /** As cm spelled it. */
    static String server(VirtualFile root, String path, Merges.Running r) {
        String p = path.substring(root.getPath().length());
        for (Merges.Conflict c : r.conflicts()) if (c.path().equalsIgnoreCase(p)) return c.path();
        return p;
    }

    void abort(VirtualFile root) {
        BranchOperations.of(project).inBackground("Reading the merge", indicator -> {
            Merges.Running r = running(root);
            if (r == null) {
                VcsNotifier.getInstance(project).notifyMinorWarning(ID, "Abort Merge", "There is no merge in the workspace.");
                return;
            }
            later(() -> {
                if (Messages.showYesNoDialog(project, "Take back \"" + r.title() + "\"?\n\nThe files it changed go back to how they were before it, including anything you edited in them since. Your other local changes stay.", "Abort Merge", "Abort Merge", Messages.getCancelButton(), Messages.getWarningIcon()) != Messages.YES) return;
                BranchOperations.of(project).inBackground("Taking back " + r.title(), i -> {
                    int files = abortNow(root);
                    VcsNotifier.getInstance(project).notifySuccess(ID, "Took back " + r.title(), files + (files == 1 ? " file" : " files"));
                });
            });
        });
    }

    /** Not on the UI thread. */
    public int abortNow(VirtualFile root) throws VcsException {
        Merges.Running r = running(root);
        if (r == null) return 0;
        Path path = Path.of(root.getPath());
        CmException[] failure = {null};
        int[] files = {0};
        new VcsFreezingProcess(project, "Taking back " + r.title(), () -> {
            try {
                files[0] = Merges.undo(cm(), path, r, Branches.pending(cm(), path)).size();
            } catch (CmException e) {
                failure[0] = e;
            } finally {
                BranchOperations.refreshPaths(root, r.touched());
            }
        }).execute();
        VcsDirtyScopeManager.getInstance(project).markEverythingDirty();
        if (failure[0] != null) throw new VcsException(failure[0].getMessage(), failure[0]);
        forget(root);
        ChangeListManager lists = ChangeListManager.getInstance(project);
        lists.invokeAfterUpdate(false, () -> {
            LocalChangeList list = lists.areChangeListsEnabled() ? lists.findChangeList(r.title()) : null;
            if (list != null && list.getChanges().isEmpty() && !list.isDefault()) lists.removeChangeList(list);
        });
        return files[0];
    }

    /** {@code branch} into the current one, as it is on the server now. */
    void mergeBranch(VirtualFile root, String branch) {
        BranchOperations operations = BranchOperations.of(project);
        operations.inBackground("Reading " + branch, indicator -> {
            Integer head = operations.fresh(root).branches.get(branch);
            if (head == null) throw new VcsException("There is no branch " + branch + " any more");
            String title = "Merge " + branch + " into " + operations.current(root);
            later(() -> merge(root, new Merges.Source(Merges.Kind.MERGE, head), title, title));
        });
    }

    void mergeCommit(VirtualFile root, Merges.Kind kind, int changeset) {
        BranchOperations.of(project).inBackground("Reading cs:" + changeset, indicator -> {
            Snapshot s = BranchOperations.of(project).snapshot(root);
            Changeset c = s.get(changeset);
            if (c == null) throw new VcsException("There is no changeset " + changeset);
            String title = title(kind, s, c);
            later(() -> merge(root, new Merges.Source(kind, changeset), title, title + (c.comment().strip().contains("\n") && kind == Merges.Kind.CHERRY_PICK ? "\n\n" + c.comment().strip() : "")));
        });
    }

    public static String title(Merges.Kind kind, Snapshot s, Changeset c) {
        String first = c.comment().strip().lines().findFirst().orElse("");
        return (kind == Merges.Kind.REVERT ? "Revert cs:" + c.id() : "Cherry-pick cs:" + c.id() + " from " + c.branch()) + (first.isEmpty() ? "" : ": " + first);
    }

    /** Not on the UI thread. */
    public void labelNow(VirtualFile root, String name, int changeset) throws VcsException {
        try {
            Labels.create(cm(), repositories.root(root).workspaceNow().repository(), name, changeset, repositories.root(root).snapshot(0));
            BranchOperations.of(project).refreshLog(root);
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
    }

    void label(VirtualFile root, int changeset) {
        String name = Messages.showInputDialog(project, "Name of the label for cs:" + changeset, "New Label", null, "", new com.intellij.openapi.ui.InputValidatorEx() {
            @Override
            public String getErrorText(String s) {
                return s.isEmpty() ? null : Labels.problem(s);
            }

            @Override
            public boolean checkInput(String s) {
                return Labels.problem(s) == null;
            }

            @Override
            public boolean canClose(String s) {
                return checkInput(s);
            }
        });
        if (name == null) return;
        BranchOperations.of(project).inBackground("Creating label " + name, indicator -> {
            labelNow(root, name, changeset);
            VcsNotifier.getInstance(project).notifySuccess(ID, "Created label " + BranchOperations.escape(name), "cs:" + changeset);
        });
    }

    /** Not on the UI thread. */
    public List<Shelves.Shelve> shelves(VirtualFile root) throws VcsException {
        try {
            return Shelves.list(cm(), repositories.root(root).workspace().repository(), LogRepositories.CHECK);
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
    }

    /** Not on the UI thread. */
    public int shelveNow(VirtualFile root, Collection<Change> chosen, String comment) throws VcsException {
        List<Checkin.Item> items = new ArrayList<>();
        Set<String> touched = new LinkedHashSet<>();
        for (Change c : chosen) {
            FilePath p = PlasticCheckin.path(c);
            items.add(new Checkin.Item(p.getPath(), p.isDirectory() || Files.isDirectory(Path.of(p.getPath()))));
            for (String each : paths(c)) if (each.length() > root.getPath().length()) touched.add(each.substring(root.getPath().length()));
        }
        Collection<Change> others = new HashSet<>(ChangeListManager.getInstance(project).getAllChanges());
        others.removeAll(chosen);
        return shelve(root, items, others.stream().map(c -> PlasticCheckin.path(c).getPath()).toList(), touched, comment);
    }

    /** Edited files only, before an update. */
    int shelveFiles(VirtualFile root, List<Branches.Pending> files, String comment) throws VcsException {
        return shelve(root, files.stream().map(p -> new Checkin.Item(root.getPath() + p.path(), false)).toList(), List.of(), new LinkedHashSet<>(files.stream().map(Branches.Pending::path).toList()), comment);
    }

    /** What an update had set aside. The shelve stays on the server as long as something is in conflict. */
    Merges.Running bringBack(VirtualFile root, int id, Consumer<String> progress) throws VcsException {
        Outcome o = mergeNow(root, new Merges.Source(Merges.Kind.SHELVE, id), "Local changes from shelve " + id, null, this::choose, progress);
        if (o.running == null) throw new VcsException(o.obstacles.isEmpty() ? o.said : String.join("\n", o.obstacles));
        if (o.running.resolved()) {
            // They are ordinary local changes again; Abort Merge must not throw them away.
            forget(root);
            deleteShelveNow(root, id);
        }
        return o.running;
    }

    private int shelve(VirtualFile root, List<Checkin.Item> items, List<String> others, Set<String> touched, String comment) throws VcsException {
        int[] id = {-1};
        CmException[] failure = {null};
        new VcsFreezingProcess(project, "Shelving", () -> {
            try {
                Path path = Path.of(root.getPath());
                if (Branches.pending(cm(), path).stream().anyMatch(Branches.Pending::merged)) throw new CmException("There is a merge that is not committed yet. A shelve would lose where its changes came from. Commit or abort it first.");
                id[0] = Shelves.create(cm(), path, repositories.root(root).workspaceNow().repository(), items, others, comment);
            } catch (CmException e) {
                failure[0] = e;
            } finally {
                BranchOperations.refreshPaths(root, touched);
            }
        }).execute();
        VcsDirtyScopeManager.getInstance(project).markEverythingDirty();
        if (failure[0] != null) throw new VcsException(failure[0].getMessage(), failure[0]);
        return id[0];
    }

    void shelve(VirtualFile root, Collection<Change> chosen) {
        String comment = Messages.showInputDialog(project, "Keeps " + chosen.size() + (chosen.size() == 1 ? " change" : " changes") + " on the Plastic server and takes " + (chosen.size() == 1 ? "it" : "them") + " out of the workspace.\nComment:", "Shelve on Server", null);
        if (comment == null) return;
        BranchOperations.of(project).inBackground("Shelving", indicator -> {
            int id = shelveNow(root, chosen, comment);
            VcsNotifier.getInstance(project).notifySuccess(ID, "Shelved as number " + id, "Bring it back with \"Shelves on Server\" in the Unity Version Control menu.");
        });
    }

    void unshelve(VirtualFile root, Shelves.Shelve s) {
        merge(root, new Merges.Source(Merges.Kind.SHELVE, s.id()), "Shelve " + s.id() + (s.comment().isEmpty() ? "" : ": " + s.comment().lines().findFirst().orElse("")), s.comment());
    }

    void deleteShelve(VirtualFile root, Shelves.Shelve s) {
        if (Messages.showYesNoDialog(project, "Delete shelve " + s.id() + (s.comment().isEmpty() ? "" : " (" + s.comment() + ")") + " from the server?\n\nIts changes cannot be brought back after that.", "Delete Shelve", "Delete", Messages.getCancelButton(), Messages.getWarningIcon()) != Messages.YES) return;
        BranchOperations.of(project).inBackground("Deleting shelve " + s.id(), indicator -> {
            deleteShelveNow(root, s.id());
            VcsNotifier.getInstance(project).notifySuccess(ID, "Deleted shelve " + s.id(), "");
        });
    }

    /** Not on the UI thread. */
    public void deleteShelveNow(VirtualFile root, int id) throws VcsException {
        try {
            Shelves.delete(cm(), repositories.root(root).workspaceNow().repository(), id);
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
    }
}
