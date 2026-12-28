package com.byteplugins.plasticlog;

import com.byteplugins.plasticlog.core.Branches;
import com.byteplugins.plasticlog.core.CmException;
import com.byteplugins.plasticlog.core.FileChange;
import com.byteplugins.plasticlog.core.Snapshot;
import com.byteplugins.plasticlog.core.Workspace;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.VcsNotifier;
import com.intellij.openapi.vcs.VcsRoot;
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager;
import com.intellij.openapi.vcs.changes.VcsFreezingProcess;
import com.intellij.openapi.vcs.changes.ui.ChangesViewContentManager;
import com.intellij.openapi.vcs.update.RefreshVFsSynchronously;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.vcs.log.data.VcsLogData;
import com.intellij.vcs.log.impl.VcsProjectLog;
import com.unity.versioncontrol.application.PlasticVcs;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Switches and creates branches, and tells Rider what changed on disk. */
@Service(Service.Level.PROJECT)
public final class BranchOperations {
    /** {@code obstacles}: why nothing was changed, one line for each file; empty when the workspace was switched. */
    public record Outcome(String branch, List<String> obstacles) {}

    private record Plan(int target, List<String> obstacles, List<FileChange> changes) {}

    private static final String ID = "plasticlog.branch";
    private static final String LEFT_BEHIND = "Plastic cannot take these local changes to another branch:";

    private final Project project;
    private final LogRepositories repositories;

    public BranchOperations(Project project) {
        this.project = project;
        this.repositories = project.getService(LogRepositories.class);
    }

    static BranchOperations of(Project project) {
        return project.getService(BranchOperations.class);
    }

    List<VirtualFile> roots() {
        List<VirtualFile> out = new ArrayList<>();
        for (VcsRoot r : ProjectLevelVcsManager.getInstance(project).getAllVcsRoots()) if (r.getVcs() instanceof PlasticVcs) out.add(r.getPath());
        return out;
    }

    /** Null when the workspace is not on a branch or cannot be read. */
    String current(VirtualFile root) {
        try {
            return repositories.root(root).workspace().branch();
        } catch (CmException e) {
            return null;
        }
    }

    /** The history in memory, read from the server only if there is none yet. */
    Snapshot snapshot(VirtualFile root) throws VcsException {
        return repositories.root(root).snapshot();
    }

    /** Asks the server: a branch may have moved on, or be new, since the Log was read. */
    Snapshot fresh(VirtualFile root) throws VcsException {
        return repositories.root(root).snapshot(0);
    }

    int loaded(VirtualFile root) {
        try {
            return repositories.root(root).workspace().changeset();
        } catch (CmException e) {
            return -1;
        }
    }

    /** Asks and reports on screen. */
    void switchTo(VirtualFile root, String branch) {
        inBackground("Switching to " + branch, indicator -> {
            Outcome o = switchNow(root, branch, indicator::setText2);
            if (o.obstacles.isEmpty()) done("Switched to " + branch, "");
            else later(() -> blocked("Cannot switch to " + branch + " yet", LEFT_BEHIND, o.obstacles, false));
        });
    }

    void create(VirtualFile root, String parent, String name, int base, boolean switchTo) {
        inBackground("Creating branch " + name, indicator -> {
            Outcome o = createNow(root, parent, name, base, switchTo, indicator::setText2);
            if (o.branch != null) done("Created " + o.branch, switchTo ? "The workspace is on it now." : "The workspace stays on " + current(root) + ".");
            else later(() -> {
                if (blocked("Cannot switch to a new branch yet", LEFT_BEHIND, o.obstacles, true)) create(root, parent, name, base, false);
            });
        });
    }

    interface Work {
        void run(ProgressIndicator indicator) throws VcsException;
    }

    void inBackground(String title, Work work) {
        // cm compares the files on disk.
        FileDocumentManager.getInstance().saveAllDocuments();
        new Task.Backgroundable(project, title, false) {
            @Override
            public void run(ProgressIndicator indicator) {
                indicator.setIndeterminate(true);
                try {
                    work.run(indicator);
                } catch (VcsException e) {
                    VcsNotifier.getInstance(project).notifyError(ID, title + " failed", escape(e.getMessage()));
                }
            }
        }.queue();
    }

    private void done(String title, String text) {
        VcsNotifier.getInstance(project).notifySuccess(ID, title, escape(text));
    }

    static String escape(String text) {
        return com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(text).replace("\n", "<br>");
    }

    private void later(Runnable r) {
        ApplicationManager.getApplication().invokeLater(r, project.getDisposed());
    }

    /** Whether to create the branch without switching. */
    boolean blocked(String title, String why, List<String> obstacles, boolean creating) {
        int shown = Math.min(obstacles.size(), 12);
        String text = why + "\n\n" + String.join("\n", obstacles.subList(0, shown)) + (obstacles.size() > shown ? "\n... and " + (obstacles.size() - shown) + " more" : "")
                + "\n\nCommit, undo or shelve them first. Nothing was changed.";
        List<String> buttons = new ArrayList<>(List.of("Open Commit Tab"));
        if (creating) buttons.add("Create Without Switching");
        buttons.add(Messages.getCancelButton());
        int answer = Messages.showDialog(project, text, title, buttons.toArray(String[]::new), 0, Messages.getWarningIcon());
        if (answer == 0) openCommitTab();
        return creating && answer == 1;
    }

    void openCommitTab() {
        ToolWindow w = ChangesViewContentManager.getToolWindowFor(project, ChangesViewContentManager.LOCAL_CHANGES);
        if (w != null) w.activate(null);
    }

    /** Not on the UI thread. */
    public Outcome switchNow(VirtualFile root, String branch, Consumer<String> progress) throws VcsException {
        try {
            Integer head = repositories.root(root).snapshot(0).branches.get(branch);
            if (head == null) throw new VcsException("There is no branch " + branch + " any more");
            Plan plan = plan(root, head);
            if (plan.obstacles.isEmpty()) go(root, branch, plan, progress);
            return new Outcome(branch, plan.obstacles);
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
    }

    /** Not on the UI thread. The branch of the outcome is null when nothing was created. */
    public Outcome createNow(VirtualFile root, String parent, String name, int base, boolean switchTo, Consumer<String> progress) throws VcsException {
        try {
            // Asked first, so that no branch is left behind that nobody could switch to.
            Plan plan = switchTo ? plan(root, base) : null;
            if (plan != null && !plan.obstacles.isEmpty()) return new Outcome(null, plan.obstacles);
            String branch = Branches.create(LogRepositories.Root.cm(), repositories.root(root).workspaceNow().repository(), parent, name, base);
            if (plan == null) {
                refreshLog(root);
            } else {
                try {
                    go(root, branch, plan, progress);
                } catch (CmException | VcsException e) {
                    throw new VcsException("The branch " + branch + " was created, but switching to it failed: " + e.getMessage(), e);
                }
            }
            return new Outcome(branch, List.of());
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
    }

    private Plan plan(VirtualFile root, int target) throws CmException, VcsException {
        LogRepositories.Root r = repositories.root(root);
        Workspace w = r.workspaceNow();
        List<Branches.Pending> pending = Branches.pending(LogRepositories.Root.cm(), r.path());
        if (w.changeset() < 0) {
            List<String> all = pending.stream().filter(p -> !p.kind().equals("PR")).map(p -> p.path().substring(1)).toList();
            return new Plan(target, all, null);
        }
        List<FileChange> changes = r.repository().between(w.changeset(), target, LogRepositories.CHECK);
        return new Plan(target, Branches.obstacles(LogRepositories.Root.cm(), r.path(), w.repository(), w.changeset(), pending, changes), changes);
    }

    private void go(VirtualFile root, String branch, Plan plan, Consumer<String> progress) throws CmException, VcsException {
        LogRepositories.Root r = repositories.root(root);
        CmException[] failure = {null};
        String repository = r.workspaceNow().repository();
        // Keeps Rider from reading files and local changes halfway.
        new VcsFreezingProcess(project, "Switching to " + branch, () -> {
            try {
                Branches.switchTo(LogRepositories.Root.cm(), r.path(), repository, branch, progress);
            } catch (CmException e) {
                failure[0] = e;
            } finally {
                refreshFiles(root, plan.changes);
            }
        }).execute();
        VcsDirtyScopeManager.getInstance(project).markEverythingDirty();
        refreshLog(root);
        later(() -> {
            if (ProjectLevelVcsManager.getInstance(project).getVcsFor(root) instanceof PlasticVcs v) v.updateStatusBar();
        });
        Workspace now = r.workspaceNow();
        boolean there = branch.equals(now.branch());
        if (failure[0] != null && there) throw new VcsException("The workspace is on " + branch + " now, but not every file was updated. Run Update Project.\n" + failure[0].getMessage(), failure[0]);
        if (failure[0] != null) throw failure[0];
        if (!there) throw new VcsException("cm reported no problem, but the workspace is on " + now.branch());
        // -1 when it cannot be read; a check-in on the branch in the meantime gives a higher one.
        if (now.changeset() >= 0 && now.changeset() < plan.target) throw new VcsException("The workspace is on " + branch + ", but at changeset " + now.changeset() + " instead of " + plan.target + ". Run Update Project.");
    }

    /** Only what was touched, unless looking those up one by one takes longer than going through everything Rider knows. */
    static void refreshFiles(VirtualFile root, List<FileChange> changes) {
        Set<String> paths = changes == null ? null : new HashSet<>();
        if (changes != null) for (FileChange c : changes) {
            if (c.oldPath() != null) paths.add(c.oldPath());
            if (c.newPath() != null) paths.add(c.newPath());
        }
        refreshPaths(root, paths);
    }

    /** {@code server}: server paths; null for everything. */
    static void refreshPaths(VirtualFile root, Set<String> server) {
        try {
            if (server == null || server.size() > 2000) {
                root.refresh(false, true);
                return;
            }
            Set<Path> paths = new HashSet<>();
            Path base = Path.of(root.getPath());
            for (String p : server) paths.add(base.resolve(p.substring(1)));
            RefreshVFsSynchronously.INSTANCE.refreshFiles(paths);
        } catch (RuntimeException e) {
            Logger.getInstance(BranchOperations.class).warn("Cannot refresh the changed files", e);
            root.refresh(true, true);
        }
    }

    void refreshLog(VirtualFile root) {
        later(() -> {
            VcsLogData log = VcsProjectLog.getInstance(project).getDataManager();
            if (log != null && log.getLogProviders().containsKey(root)) log.refresh(List.of(root));
            else AppExecutorUtil.getAppExecutorService().execute(() -> {
                try {
                    repositories.root(root).snapshot(0);
                } catch (VcsException e) {
                    Logger.getInstance(BranchOperations.class).info("Cannot read the branches: " + e.getMessage());
                }
            });
        });
    }
}
