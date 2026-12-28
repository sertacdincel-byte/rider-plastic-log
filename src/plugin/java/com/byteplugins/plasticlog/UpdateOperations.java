package com.byteplugins.plasticlog;

import com.byteplugins.plasticlog.core.Branches;
import com.byteplugins.plasticlog.core.Changeset;
import com.byteplugins.plasticlog.core.CmException;
import com.byteplugins.plasticlog.core.FileChange;
import com.byteplugins.plasticlog.core.Merges;
import com.byteplugins.plasticlog.core.Snapshot;
import com.byteplugins.plasticlog.core.Updates;
import com.byteplugins.plasticlog.core.Workspace;
import com.intellij.notification.NotificationAction;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.VcsNotifier;
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager;
import com.intellij.openapi.vcs.changes.VcsFreezingProcess;
import com.intellij.openapi.vcs.update.SequentialUpdatesContext;
import com.intellij.openapi.vcs.update.UpdateEnvironment;
import com.intellij.openapi.vcs.update.UpdateSession;
import com.intellij.openapi.vcs.update.UpdatedFiles;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.vcs.log.impl.VcsLogNavigationUtil;
import com.intellij.vcs.log.impl.VcsProjectLog;
import com.unity.versioncontrol.application.PlasticVcs;

import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** What fetch and pull are in Git: reads the history again, and brings the workspace to the newest changeset of its branch. */
@Service(Service.Level.PROJECT)
public final class UpdateOperations {
    /**
     * {@code to} equals {@code from} when nothing was updated: because of {@code obstacles}, because there was nothing new, or because the user said no.
     * {@code back}: what became of the local edits that had to be set aside; null when there were none.
     */
    public record Outcome(int from, int to, int changesets, int files, List<String> obstacles, boolean declined, Merges.Running back) {}

    private static final String ID = "plasticlog.update";
    static final String ACTION = "Vcs.UpdateProject";

    private final Project project;
    private final LogRepositories repositories;

    public UpdateOperations(Project project) {
        this.project = project;
        this.repositories = project.getService(LogRepositories.class);
    }

    static UpdateOperations of(Project project) {
        return project.getService(UpdateOperations.class);
    }

    /** How many changesets the branch has on the server that are not loaded, as far as the Log knows. Never asks the server. */
    int incoming(VirtualFile root) {
        Snapshot s = repositories.root(root).known();
        if (s == null) return 0;
        try {
            Workspace w = repositories.root(root).workspace();
            return w.branch() == null || w.changeset() < 0 ? 0 : incoming(s, w.branch(), w.changeset());
        } catch (CmException e) {
            return 0;
        }
    }

    private static int incoming(Snapshot s, String branch, int loaded) {
        return (int) s.changesets.stream().filter(c -> c.id() > loaded && c.branch().equals(branch)).count();
    }

    /** Asks and reports on screen. Nothing on disk changes. */
    void fetch() {
        BranchOperations branches = BranchOperations.of(project);
        branches.inBackground("Fetching", indicator -> {
            int added = 0, mine = 0;
            for (VirtualFile root : branches.roots()) {
                added += fetchNow(root);
                mine += incoming(root);
            }
            String text = mine == 0 ? "Your branch has nothing newer." : mine + (mine == 1 ? " changeset" : " changesets") + " on your branch to update to.";
            var n = VcsNotifier.getInstance(project).notifySuccess(ID, added == 0 ? "Nothing new on the server" : added + (added == 1 ? " new changeset" : " new changesets") + " on the server", text);
            if (mine > 0) n.addAction(NotificationAction.createSimpleExpiring("Update Project", this::update));
        });
    }

    /** Not on the UI thread. How many changesets are new. */
    public int fetchNow(VirtualFile root) throws VcsException {
        Snapshot before = repositories.root(root).known(), now = repositories.root(root).snapshot(0);
        BranchOperations.of(project).refreshLog(root);
        return before == null ? 0 : Math.max(0, now.changesets.size() - before.changesets.size());
    }

    /** Rider's own Update Project, so that every button and the shortcut do the same. */
    void update() {
        AnAction a = ActionManager.getInstance().getAction(ACTION);
        if (a != null) ActionUtil.invokeAction(a, id -> CommonDataKeys.PROJECT.is(id) ? project : null, "PlasticLog", null, null);
    }

    /** Not on the UI thread. {@code setAside}: gets the files changed on both sides, answers whether to shelve them for the update. */
    public Outcome updateNow(VirtualFile root, Predicate<List<String>> setAside, Consumer<String> progress) throws VcsException {
        ApplicationManager.getApplication().invokeAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments());
        LogRepositories.Root r = repositories.root(root);
        MergeOperations merges = MergeOperations.of(project);
        try {
            Snapshot s = r.snapshot(0);
            Workspace w = r.workspaceNow();
            if (w.branch() == null || w.changeset() < 0) throw new VcsException("The workspace is not on a branch. Switch to one first.");
            int from = w.changeset(), to = s.branches.getOrDefault(w.branch(), from);
            BranchOperations.of(project).refreshLog(root);
            if (to <= from) return new Outcome(from, from, 0, 0, List.of(), false, null);
            Merges.Running running = merges.running(root);
            if (running != null && !running.resolved()) throw new VcsException("\"" + running.title() + "\" still has conflicts. Resolve or abort it first.");
            List<Branches.Pending> pending = Branches.pending(LogRepositories.Root.cm(), r.path());
            if (pending.stream().anyMatch(Branches.Pending::merged)) throw new VcsException("There is a merge that is not committed yet. Commit or abort it first.");
            List<FileChange> changes = r.repository().between(from, to, LogRepositories.CHECK);
            Updates.Plan plan = Updates.plan(LogRepositories.Root.cm(), r.path(), w.repository(), from, pending, changes);
            if (!plan.obstacles().isEmpty()) return new Outcome(from, from, 0, 0, plan.obstacles(), false, null);
            int shelve = -1;
            if (!plan.edits().isEmpty()) {
                if (!setAside.test(plan.edits().stream().map(p -> p.path().substring(1)).toList())) return new Outcome(from, from, 0, 0, List.of(), true, null);
                shelve = merges.shelveFiles(root, plan.edits(), "Local changes before updating to cs:" + to);
            }
            CmException[] failure = {null};
            new VcsFreezingProcess(project, "Updating", () -> {
                try {
                    Updates.run(LogRepositories.Root.cm(), r.path(), plan.same(), progress);
                } catch (CmException e) {
                    failure[0] = e;
                } finally {
                    BranchOperations.refreshFiles(root, changes);
                }
            }).execute();
            VcsDirtyScopeManager.getInstance(project).markEverythingDirty();
            ApplicationManager.getApplication().invokeLater(() -> {
                if (ProjectLevelVcsManager.getInstance(project).getVcsFor(root) instanceof PlasticVcs v) v.updateStatusBar();
            }, project.getDisposed());
            Workspace now = r.workspaceNow();
            if (failure[0] == null && now.changeset() >= 0 && now.changeset() < to) failure[0] = new CmException("cm reported no problem, but the workspace is at changeset " + now.changeset() + " instead of " + to);
            Merges.Running back = null;
            // Also after a failure: nothing was updated then, and they fit as before.
            if (shelve >= 0) {
                try {
                    back = merges.bringBack(root, shelve, progress);
                } catch (VcsException e) {
                    throw new VcsException((failure[0] == null ? "The workspace was updated" : "The update failed: " + failure[0].getMessage() + "\nNothing was lost") + ", but your edits could not be put back. They are in shelve " + shelve + "; bring it back with \"Shelves on Server\" in the Unity Version Control menu.\n" + e.getMessage(), e);
                }
            }
            if (failure[0] != null) throw failure[0];
            int loaded = Math.max(to, now.changeset());
            return new Outcome(from, loaded, incoming(s, w.branch(), from), (int) changes.stream().filter(c -> !c.directory()).count(), List.of(), false, back);
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
    }

    private boolean ask(List<String> files) {
        int shown = Math.min(files.size(), 12);
        int[] answer = {1};
        ApplicationManager.getApplication().invokeAndWait(() -> answer[0] = Messages.showDialog(project, "These files were changed here and on the server:\n\n" + String.join("\n", files.subList(0, shown)) + (files.size() > shown ? "\n... and " + (files.size() - shown) + " more" : "")
                + "\n\nYour version is shelved on the server, the workspace is updated, and then your changes are merged back in. If both sides changed the same place, you decide in the merge window.", "Update Project", new String[]{"Shelve, Update and Merge", Messages.getCancelButton()}, 0, Messages.getQuestionIcon()));
        return answer[0] == 0;
    }

    /** Runs behind Rider's Update Project and reports on screen. */
    private void updateAndReport(VirtualFile root, ProgressIndicator indicator) {
        VcsNotifier notifier = VcsNotifier.getInstance(project);
        BranchOperations branches = BranchOperations.of(project);
        try {
            Outcome o = updateNow(root, this::ask, indicator::setText2);
            if (!o.obstacles.isEmpty()) {
                ApplicationManager.getApplication().invokeLater(() -> branches.blocked("Cannot update yet", "Plastic cannot keep these local changes in an update:", o.obstacles, false), project.getDisposed());
            } else if (o.declined) {
                notifier.notifyMinorInfo(ID, "Update Project", "Nothing was changed.");
            } else if (o.to == o.from) {
                notifier.notifySuccess(ID, "Everything is up to date", BranchOperations.escape(branches.current(root) + " is at cs:" + o.from));
            } else {
                boolean open = o.back != null && !o.back.resolved();
                notifier.notifySuccess(ID, "Updated to cs:" + o.to, o.files + (o.files == 1 ? " file" : " files") + " from " + o.changesets + (o.changesets == 1 ? " changeset" : " changesets") + (open ? ". Some of your edits conflict with them." : o.back != null ? ". Your edits were merged in." : ""))
                        .addAction(NotificationAction.createSimple("Show in Log", () -> show(root, o.to)));
                if (open) ApplicationManager.getApplication().invokeLater(() -> MergeOperations.of(project).resolve(root), project.getDisposed());
            }
        } catch (VcsException e) {
            notifier.notifyError(ID, "Update failed", BranchOperations.escape(e.getMessage()));
        }
    }

    private void show(VirtualFile root, int changeset) {
        Snapshot s = repositories.root(root).known();
        Changeset c = s == null ? null : s.get(changeset);
        if (c != null) VcsProjectLog.runInMainLog(project, ui -> {
            VcsLogNavigationUtil.jumpToHash(ui, c.hash(), false, true);
            return kotlin.Unit.INSTANCE;
        });
    }

    /** Puts Rider's Update Project to work, which the official plugin leaves out. */
    static final class Environment implements UpdateEnvironment {
        private final Project project;

        Environment(Project project) {
            this.project = project;
        }

        @Override
        public void fillGroups(UpdatedFiles files) {}

        @Override
        public UpdateSession updateDirectories(FilePath[] paths, UpdatedFiles files, ProgressIndicator indicator, Ref<SequentialUpdatesContext> context) {
            indicator.setIndeterminate(true);
            for (VirtualFile root : BranchOperations.of(project).roots()) of(project).updateAndReport(root, indicator);
            return new UpdateSession() {
                @Override
                public List<VcsException> getExceptions() {
                    return List.of();
                }

                @Override
                public void onRefreshFilesCompleted() {}

                @Override
                public boolean isCanceled() {
                    return false;
                }
            };
        }

        @Override
        public Configurable createConfigurable(Collection<FilePath> files) {
            return null;
        }

        @Override
        public boolean validateOptions(Collection<FilePath> files) {
            return true;
        }

        @Override
        public boolean hasCustomNotification() {
            return true;
        }
    }
}
