package com.byteplugins.plasticlog;

import com.byteplugins.plasticlog.core.Changeset;
import com.byteplugins.plasticlog.core.Snapshot;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.Separator;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.popup.JBPopup;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.impl.ExpandableComboAction;
import com.intellij.vcs.log.CommitId;
import com.intellij.vcs.log.VcsLogCommitSelection;
import com.intellij.vcs.log.VcsLogDataKeys;
import com.intellij.vcs.log.impl.VcsProjectLog;
import com.intellij.vcs.log.impl.VcsLogNavigationUtil;

import java.awt.datatransfer.StringSelection;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;

/** What can be done with a branch, shared by the tree beside the Log, the toolbar and the menus. */
public final class BranchActions {
    private BranchActions() {}

    /** An action whose text is a branch name must not lose its underscores to a mnemonic. */
    static AnAction action(String text, BooleanSupplier enabled, Runnable run) {
        return action(text, ActionUpdateThread.BGT, enabled, run);
    }

    static AnAction action(String text, ActionUpdateThread thread, BooleanSupplier enabled, Runnable run) {
        DumbAwareAction a = new DumbAwareAction() {
            @Override
            public ActionUpdateThread getActionUpdateThread() {
                return thread;
            }

            @Override
            public void update(AnActionEvent e) {
                e.getPresentation().setEnabled(enabled.getAsBoolean());
            }

            @Override
            public void actionPerformed(AnActionEvent e) {
                run.run();
            }
        };
        a.getTemplatePresentation().setText(text, false);
        return a;
    }

    static List<AnAction> forBranch(Project project, VirtualFile root, String branch) {
        BranchOperations operations = BranchOperations.of(project);
        return List.of(
                action("Switch to This Branch", () -> !branch.equals(operations.current(root)), () -> operations.switchTo(root, branch)),
                action("New Branch from This...", () -> true, () -> newBranch(project, root, branch, -1)),
                action("Merge into Current Branch", () -> operations.current(root) != null && !branch.equals(operations.current(root)), () -> MergeOperations.of(project).mergeBranch(root, branch)),
                Separator.getInstance(),
                action("Show in Log", () -> true, () -> VcsProjectLog.runInMainLog(project, ui -> {
                    VcsLogNavigationUtil.jumpToBranch(ui, root, branch, false, true);
                    return kotlin.Unit.INSTANCE;
                })),
                action("Copy Name", () -> true, () -> CopyPasteManager.getInstance().setContents(new StringSelection(branch))));
    }

    /** {@code base} -1 stands for the head of {@code parent}. */
    static void newBranch(Project project, VirtualFile root, String parent, int base) {
        try {
            Snapshot s = ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> BranchOperations.of(project).fresh(root), "Reading Branches", true, project);
            int start = base >= 0 ? base : s.branches.getOrDefault(parent, -1);
            if (start < 0) throw new VcsException("There is no branch " + parent + " any more");
            NewBranchDialog.ask(project, root, parent, start, s.branches.keySet());
        } catch (VcsException e) {
            Messages.showErrorDialog(project, e.getMessage(), "New Branch");
        }
    }

    /** As in Git the new branch starts at what is loaded, so that edited files can come along. */
    private static void newBranchHere(Project project, VirtualFile root) {
        BranchOperations operations = BranchOperations.of(project);
        String current = operations.current(root);
        if (current == null) Messages.showErrorDialog(project, "The workspace is not on a branch. Create one from a branch in the Log.", "New Branch");
        else newBranch(project, root, current, operations.loaded(root));
    }

    /** Text of the toolbar button: the end of the name, which is what tells branches apart. */
    static String shortName(String branch) {
        return branch.substring(branch.lastIndexOf('/', Math.max(0, branch.length() - 1)) + 1);
    }

    static DefaultActionGroup popup(Project project) {
        DefaultActionGroup all = new DefaultActionGroup();
        BranchOperations operations = BranchOperations.of(project);
        PlasticRefs refs = new PlasticRefs(project, null);
        List<VirtualFile> roots = operations.roots();
        AnAction update = action("Update Project", () -> true, () -> UpdateOperations.of(project).update());
        update.getTemplatePresentation().setIcon(AllIcons.Actions.CheckOut);
        all.add(update);
        AnAction fetch = action("Fetch", () -> true, () -> UpdateOperations.of(project).fetch());
        fetch.getTemplatePresentation().setIcon(AllIcons.Vcs.Fetch);
        all.add(fetch);
        for (VirtualFile root : roots) {
            if (roots.size() > 1) all.addSeparator(root.getName());
            AnAction create = action("New Branch...", () -> true, () -> newBranchHere(project, root));
            create.getTemplatePresentation().setIcon(AllIcons.General.Add);
            all.add(create);
            String current = operations.current(root);
            List<String> branches = new ArrayList<>();
            try {
                branches.addAll(operations.snapshot(root).branches.keySet());
            } catch (VcsException e) {
                all.addSeparator("Cannot read the branches: " + e.getMessage());
            }
            branches.sort(Comparator.<String>comparingInt(b -> b.equals(current) ? 0 : refs.favorite(b) ? 1 : 2).thenComparing(Comparator.naturalOrder()));
            int kind = -1;
            for (String b : branches) {
                int now = b.equals(current) ? 0 : refs.favorite(b) ? 1 : 2;
                if (now != kind) all.addSeparator(now == 0 ? "Current" : now == 1 ? "Favorites" : "Branches");
                kind = now;
                DefaultActionGroup one = new DefaultActionGroup(forBranch(project, root, b));
                one.setPopup(true);
                one.getTemplatePresentation().setText(b, false);
                one.getTemplatePresentation().setIcon(now == 1 ? AllIcons.Nodes.Favorite : AllIcons.Vcs.BranchNode);
                all.add(one);
            }
        }
        return all;
    }

    private static JBPopup open(AnActionEvent e) {
        Project project = e.getProject();
        DefaultActionGroup group;
        try {
            // The first time the branches come from the server.
            group = ProgressManager.getInstance().<DefaultActionGroup, RuntimeException>runProcessWithProgressSynchronously(() -> popup(project), "Reading Branches", true, project);
        } catch (com.intellij.openapi.progress.ProcessCanceledException x) {
            return null;
        }
        return JBPopupFactory.getInstance().createActionGroupPopup("Branches", group, e.getDataContext(), JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, true);
    }

    static boolean plastic(AnActionEvent e) {
        Project project = e.getProject();
        return project != null && !project.isDisposed() && !BranchOperations.of(project).roots().isEmpty();
    }

    /** The branch button of the main toolbar. */
    public static final class Widget extends ExpandableComboAction implements com.intellij.openapi.project.DumbAware {
        @Override
        public ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }

        @Override
        public void update(AnActionEvent e) {
            Presentation p = e.getPresentation();
            p.setEnabledAndVisible(plastic(e));
            if (!p.isVisible()) return;
            BranchOperations operations = BranchOperations.of(e.getProject());
            VirtualFile root = operations.roots().getFirst();
            String branch = operations.current(root);
            int incoming = UpdateOperations.of(e.getProject()).incoming(root);
            p.setText((branch == null ? "cs:" + operations.loaded(root) : shortName(branch)) + (incoming > 0 ? " \u2193" + incoming : ""), false);
            p.setDescription(incoming > 0 ? branch + ", " + incoming + (incoming == 1 ? " newer changeset" : " newer changesets") + " on the server" : branch);
            p.setIcon(AllIcons.Vcs.Branch);
        }

        @Override
        public JBPopup createPopup(AnActionEvent e) {
            return e.getProject() == null ? null : open(e);
        }
    }

    /** Beside the branch button, as with Git. */
    public static final class Update extends DumbAwareAction {
        @Override
        public ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }

        @Override
        public void update(AnActionEvent e) {
            e.getPresentation().setEnabledAndVisible(plastic(e));
        }

        @Override
        public void actionPerformed(AnActionEvent e) {
            UpdateOperations.of(e.getProject()).update();
        }
    }

    public static final class Fetch extends DumbAwareAction {
        @Override
        public ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }

        @Override
        public void update(AnActionEvent e) {
            e.getPresentation().setEnabledAndVisible(plastic(e));
        }

        @Override
        public void actionPerformed(AnActionEvent e) {
            UpdateOperations.of(e.getProject()).fetch();
        }
    }

    public static final class Popup extends DumbAwareAction {
        @Override
        public ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }

        @Override
        public void update(AnActionEvent e) {
            e.getPresentation().setEnabledAndVisible(plastic(e));
        }

        @Override
        public void actionPerformed(AnActionEvent e) {
            JBPopup popup = open(e);
            if (popup != null) popup.showCenteredInCurrentWindow(e.getProject());
        }
    }

    public static final class Create extends DumbAwareAction {
        @Override
        public ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }

        @Override
        public void update(AnActionEvent e) {
            e.getPresentation().setEnabledAndVisible(plastic(e));
        }

        @Override
        public void actionPerformed(AnActionEvent e) {
            newBranchHere(e.getProject(), BranchOperations.of(e.getProject()).roots().getFirst());
        }
    }

    /** In the menu of a commit in the Log. */
    public static final class CreateFromCommit extends DumbAwareAction {
        @Override
        public ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }

        static CommitId commit(AnActionEvent e) {
            VcsLogCommitSelection s = e.getData(VcsLogDataKeys.VCS_LOG_COMMIT_SELECTION);
            if (s == null || s.getCommits().size() != 1 || !plastic(e)) return null;
            CommitId c = s.getCommits().getFirst();
            return BranchOperations.of(e.getProject()).roots().contains(c.getRoot()) ? c : null;
        }

        @Override
        public void update(AnActionEvent e) {
            e.getPresentation().setEnabledAndVisible(commit(e) != null);
        }

        @Override
        public void actionPerformed(AnActionEvent e) {
            CommitId c = commit(e);
            if (c == null) return;
            int id = Changeset.idOf(c.getHash().asString());
            try {
                Changeset from = BranchOperations.of(e.getProject()).snapshot(c.getRoot()).get(id);
                if (from != null) newBranch(e.getProject(), c.getRoot(), from.branch(), id);
            } catch (VcsException x) {
                Messages.showErrorDialog(e.getProject(), x.getMessage(), "New Branch");
            }
        }
    }
}
