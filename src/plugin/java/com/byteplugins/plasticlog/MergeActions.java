package com.byteplugins.plasticlog;

import com.byteplugins.plasticlog.core.Changeset;
import com.byteplugins.plasticlog.core.Merges;
import com.byteplugins.plasticlog.core.Shelves;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.vcs.VcsDataKeys;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.vcs.log.CommitId;

import java.util.ArrayList;
import java.util.List;

/** The menu items for merging, reverting, labels and shelves. */
public final class MergeActions {
    private MergeActions() {}

    private abstract static class OnCommit extends DumbAwareAction {
        @Override
        public ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }

        @Override
        public void update(AnActionEvent e) {
            e.getPresentation().setEnabledAndVisible(BranchActions.CreateFromCommit.commit(e) != null);
        }

        @Override
        public void actionPerformed(AnActionEvent e) {
            CommitId c = BranchActions.CreateFromCommit.commit(e);
            if (c != null) run(MergeOperations.of(e.getProject()), c.getRoot(), Changeset.idOf(c.getHash().asString()));
        }

        abstract void run(MergeOperations operations, VirtualFile root, int changeset);
    }

    public static final class Revert extends OnCommit {
        @Override
        void run(MergeOperations operations, VirtualFile root, int changeset) {
            operations.mergeCommit(root, Merges.Kind.REVERT, changeset);
        }
    }

    public static final class Label extends OnCommit {
        @Override
        void run(MergeOperations operations, VirtualFile root, int changeset) {
            operations.label(root, changeset);
        }
    }

    private abstract static class OnRunning extends DumbAwareAction {
        @Override
        public ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }

        private static VirtualFile root(AnActionEvent e) {
            if (!BranchActions.plastic(e)) return null;
            return BranchOperations.of(e.getProject()).roots().stream().filter(MergeOperations.of(e.getProject())::maybeRunning).findFirst().orElse(null);
        }

        @Override
        public void update(AnActionEvent e) {
            e.getPresentation().setVisible(BranchActions.plastic(e));
            e.getPresentation().setEnabled(root(e) != null);
        }

        @Override
        public void actionPerformed(AnActionEvent e) {
            VirtualFile root = root(e);
            if (root != null) run(MergeOperations.of(e.getProject()), root);
        }

        abstract void run(MergeOperations operations, VirtualFile root);
    }

    public static final class Resolve extends OnRunning {
        @Override
        void run(MergeOperations operations, VirtualFile root) {
            operations.resolve(root);
        }
    }

    public static final class Abort extends OnRunning {
        @Override
        void run(MergeOperations operations, VirtualFile root) {
            operations.abort(root);
        }
    }

    /** In the menu of the changes in the Commit tab. */
    public static final class Shelve extends DumbAwareAction {
        @Override
        public ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }

        /** The selected changes and the one workspace they are in; null when there is not exactly one. */
        private static VirtualFile root(AnActionEvent e, List<Change> chosen) {
            Change[] selected = e.getData(VcsDataKeys.CHANGES);
            if (selected == null || selected.length == 0 || !BranchActions.plastic(e)) return null;
            List<VirtualFile> roots = BranchOperations.of(e.getProject()).roots();
            VirtualFile found = null;
            for (Change c : selected) {
                String path = PlasticCheckin.path(c).getPath();
                VirtualFile in = roots.stream().filter(r -> path.startsWith(r.getPath() + "/")).findFirst().orElse(null);
                if (in == null || found != null && !found.equals(in)) return null;
                found = in;
                chosen.add(c);
            }
            return found;
        }

        @Override
        public void update(AnActionEvent e) {
            e.getPresentation().setVisible(BranchActions.plastic(e));
            e.getPresentation().setEnabled(root(e, new ArrayList<>()) != null);
        }

        @Override
        public void actionPerformed(AnActionEvent e) {
            List<Change> chosen = new ArrayList<>();
            VirtualFile root = root(e, chosen);
            if (root != null) MergeOperations.of(e.getProject()).shelve(root, chosen);
        }
    }

    public static final class ShelveList extends DumbAwareAction {
        @Override
        public ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }

        @Override
        public void update(AnActionEvent e) {
            e.getPresentation().setEnabledAndVisible(BranchActions.plastic(e));
        }

        @Override
        public void actionPerformed(AnActionEvent e) {
            Project project = e.getProject();
            try {
                DefaultActionGroup group = ProgressManager.getInstance().<DefaultActionGroup, VcsException>runProcessWithProgressSynchronously(() -> popup(project), "Reading Shelves", true, project);
                if (group.getChildrenCount() == 0) Messages.showInfoMessage(project, "You have no shelves on the server. Select changes in the Commit tab and choose \"Shelve on Server\" to make one.", "Shelves on Server");
                else JBPopupFactory.getInstance().createActionGroupPopup("Shelves on Server", group, e.getDataContext(), JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, true).showCenteredInCurrentWindow(project);
            } catch (VcsException x) {
                Messages.showErrorDialog(project, x.getMessage(), "Shelves on Server");
            } catch (ProcessCanceledException x) {
                // The user did not want to wait.
            }
        }
    }

    static DefaultActionGroup popup(Project project) throws VcsException {
        DefaultActionGroup all = new DefaultActionGroup();
        MergeOperations operations = MergeOperations.of(project);
        List<VirtualFile> roots = BranchOperations.of(project).roots();
        for (VirtualFile root : roots) {
            if (roots.size() > 1) all.addSeparator(root.getName());
            for (Shelves.Shelve s : operations.shelves(root)) {
                DefaultActionGroup one = new DefaultActionGroup(List.of(
                        BranchActions.action("Bring Back into the Workspace", () -> true, () -> operations.unshelve(root, s)),
                        BranchActions.action("Delete from Server...", ActionUpdateThread.BGT, () -> true, () -> operations.deleteShelve(root, s))));
                one.setPopup(true);
                one.getTemplatePresentation().setText(s.id() + "  " + s.date() + "  " + (s.comment().isEmpty() ? "(no comment)" : s.comment().lines().findFirst().orElse("")), false);
                all.add(one);
            }
        }
        return all;
    }
}
