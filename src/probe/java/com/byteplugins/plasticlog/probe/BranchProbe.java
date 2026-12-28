package com.byteplugins.plasticlog.probe;

import com.byteplugins.plasticlog.BranchOperations;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.Separator;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.AbstractVcs;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.VcsShowConfirmationOption;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.ui.UIUtil;
import com.intellij.vcs.log.impl.VcsLogManager;
import com.intellij.vcs.log.impl.VcsProjectLog;
import com.intellij.vcs.log.ui.MainVcsLogUi;
import com.intellij.vcs.log.visible.filters.VcsLogFilterObject;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlinx.coroutines.BuildersKt;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dialog;
import java.awt.Graphics2D;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.KeyStroke;

/** Creates branches and switches between them, then draws the Log with its branch tree. Ends on /main. */
final class BranchProbe {
    private final Probe probe;
    private final Project project;
    private final AbstractVcs vcs;
    private final VirtualFile root;
    private final Path ws;
    private final Path pictures;
    private final BranchOperations branches;
    final List<String> dialogs = new CopyOnWriteArrayList<>();
    final List<String> notifications = new CopyOnWriteArrayList<>();
    private String dir;

    BranchProbe(Probe probe, Project project, AbstractVcs vcs, VirtualFile root, Path ws, Path pictures) {
        this.probe = probe;
        this.project = project;
        this.vcs = vcs;
        this.root = root;
        this.ws = ws;
        this.pictures = pictures;
        this.branches = project.getService(BranchOperations.class);
    }

    void run() throws Exception {
        for (String id : List.of("PlasticLog.BranchWidget", "PlasticLog.Branches", "PlasticLog.NewBranch", "PlasticLog.NewBranchFromCommit"))
            probe.check(ActionManager.getInstance().getAction(id) != null, "action " + id);
        dialogs.clear();
        notifications.clear();

        long now = System.currentTimeMillis();
        dir = "probe " + now;
        Files.createDirectories(ws.resolve(dir));
        for (String f : List.of("same", "differs", "gone")) Files.writeString(ws.resolve(dir + "/" + f + ".txt"), Probe.unique());
        probe.update(project, root);
        probe.add(project, root, dir + "/same.txt", dir + "/differs.txt", dir + "/gone.txt");
        probe.check(probe.checkin(project, vcs, probe.changes(project, dir), "for the branches").isEmpty(), "files for the branches go in");
        String original = Files.readString(ws.resolve(dir + "/differs.txt"));

        // From here the official plugin may ask about appearing and disappearing files, as it does for everybody.
        for (VcsConfiguration.StandardConfirmation c : List.of(VcsConfiguration.StandardConfirmation.ADD, VcsConfiguration.StandardConfirmation.REMOVE))
            ProjectLevelVcsManager.getInstance(project).getStandardConfirmation(c, vcs).setValue(VcsShowConfirmationOption.Value.SHOW_CONFIRMATION);

        String name = "şube ğı " + now;
        int main = Workspaces.changeset(ws);
        BranchOperations.Outcome made = branches.createNow(root, "/main", name, main, false, s -> {});
        String branch = "/main/" + name;
        probe.check(branch.equals(made.branch()) && on("/main"), "a branch is created and the workspace stays: " + made);
        long t = System.nanoTime();
        probe.check(branches.switchNow(root, branch, s -> {}).obstacles().isEmpty() && on(branch), "switched to it, " + (System.nanoTime() - t) / 1_000_000 + " ms");
        clean("after switching");

        Files.writeString(ws.resolve(dir + "/differs.txt"), "on the branch\n");
        Files.writeString(ws.resolve(dir + "/new.txt"), "only on the branch\n");
        Files.delete(ws.resolve(dir + "/gone.txt"));
        silent();
        probe.update(project, root);
        probe.add(project, root, dir + "/new.txt");
        probe.check(probe.checkin(project, vcs, probe.changes(project, dir), "on the branch").isEmpty(), "a check-in on the branch");
        asking();

        t = System.nanoTime();
        probe.check(branches.switchNow(root, "/main", s -> {}).obstacles().isEmpty() && on("/main"), "back to /main, " + (System.nanoTime() - t) / 1_000_000 + " ms");
        probe.check(Files.readString(ws.resolve(dir + "/differs.txt")).equals(original) && !Files.exists(ws.resolve(dir + "/new.txt")) && Files.exists(ws.resolve(dir + "/gone.txt")), "the files are those of /main");
        probe.check(VfsUtilCore.loadText(root.findFileByRelativePath(dir + "/differs.txt")).equals(original) && root.findFileByRelativePath(dir + "/new.txt") == null && root.findFileByRelativePath(dir + "/gone.txt") != null, "Rider sees them without being told");
        clean("after switching back");

        // Saved again without a change, as Unity does; one differs on the branch, the other does not exist there.
        for (String f : List.of("differs", "gone")) Files.setLastModifiedTime(ws.resolve(dir + "/" + f + ".txt"), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 5000));
        probe.check(branches.switchNow(root, branch, s -> {}).obstacles().isEmpty() && on(branch) && Files.readString(ws.resolve(dir + "/differs.txt")).equals("on the branch\n") && !Files.exists(ws.resolve(dir + "/gone.txt")), "files that were only saved again are no obstacle");
        clean("after that");
        branches.switchNow(root, "/main", s -> {});
        Files.writeString(ws.resolve(dir + "/same.txt"), "carried\n");
        probe.check(branches.switchNow(root, branch, s -> {}).obstacles().isEmpty() && on(branch) && Files.readString(ws.resolve(dir + "/same.txt")).equals("carried\n"), "an edited file comes along");
        probe.check(branches.switchNow(root, "/main", s -> {}).obstacles().isEmpty() && Files.readString(ws.resolve(dir + "/same.txt")).equals("carried\n"), "and back");

        Files.writeString(ws.resolve(dir + "/differs.txt"), "mine\n");
        refused(branch, "differs.txt", "an edited file that differs there");
        probe.check(Files.readString(ws.resolve(dir + "/differs.txt")).equals("mine\n"), "the edit is untouched");
        // Writing the old text back would leave it changed for Plastic, which goes by the time of the file.
        cm("undo", ws.resolve(dir + "/differs.txt").toString());
        Files.writeString(ws.resolve(dir + "/new.txt"), "mine\n");
        refused(branch, "new.txt", "an unversioned file that exists there");
        Files.delete(ws.resolve(dir + "/new.txt"));
        Files.move(ws.resolve(dir + "/gone.txt"), ws.resolve(dir + "/elsewhere.txt"));
        refused(branch, "elsewhere.txt", "a file moved by hand");
        Files.move(ws.resolve(dir + "/elsewhere.txt"), ws.resolve(dir + "/gone.txt"));
        Files.writeString(ws.resolve(dir + "/added.txt"), Probe.unique());
        silent();
        probe.update(project, root);
        probe.add(project, root, dir + "/added.txt");
        asking();
        refused(branch, "added.txt", "an added file");
        fromMenu(branch);
        probe.check(within(20, () -> !dialogs.isEmpty()) && dialogs.getFirst().startsWith("Cannot switch to " + branch + " yet") && dialogs.getFirst().contains(dir + "/added.txt (added)") && dialogs.getFirst().contains("Open Commit Tab") && dialogs.size() == 1 && on("/main"), "the menu says why not: " + dialogs);
        within(5, () -> onScreen(() -> java.util.Arrays.stream(Window.getWindows()).noneMatch(w -> w instanceof Dialog && w.isShowing())));
        dialogs.clear();
        BranchOperations.Outcome none = branches.createNow(root, "/main", "never " + now, main, true, s -> {});
        probe.check(none.branch() == null && !none.obstacles().isEmpty(), "no branch is made when it could not be switched to: " + none);
        cm("undo", ws.resolve(dir + "/added.txt").toString());
        Files.deleteIfExists(ws.resolve(dir + "/added.txt"));

        made = branches.createNow(root, "/main", "taşıyan " + now, Workspaces.changeset(ws), true, s -> {});
        probe.check(made.branch() != null && on(made.branch()) && Files.readString(ws.resolve(dir + "/same.txt")).equals("carried\n"), "created and switched with an edit: " + made);
        String again = null;
        try {
            branches.createNow(root, "/main", name, main, false, s -> {});
        } catch (VcsException e) {
            again = e.getMessage();
        }
        probe.check(again != null, "an existing name is refused: " + again);
        cm("undo", ws.resolve(dir + "/same.txt").toString());

        // As from the menu.
        fromMenu("/main");
        probe.check(within(20, () -> notifications.stream().anyMatch(n -> n.contains("Switched to /main"))) && on("/main"), "the menu switches and says so: " + notifications);
        clean("at the end");
        probe.check(dialogs.isEmpty(), "nobody was asked anything: " + dialogs);

        button(name);
        picture(name);
    }

    /** Called once, before anything else. */
    BranchProbe listen() {
        watch();
        project.getMessageBus().connect().subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(Notification n) {
                notifications.add(n.getTitle() + " " + n.getContent());
            }
        });
        return this;
    }

    private void fromMenu(String branch) throws Exception {
        Method menu = BranchOperations.class.getDeclaredMethod("switchTo", VirtualFile.class, String.class);
        menu.setAccessible(true);
        ApplicationManager.getApplication().invokeAndWait(() -> invoke(menu, branches, root, branch));
    }

    private void refused(String branch, String file, String why) throws Exception {
        List<String> obstacles = branches.switchNow(root, branch, s -> {}).obstacles();
        probe.check(obstacles.size() == 1 && obstacles.getFirst().startsWith(dir + "/" + file) && on("/main"), "refused for " + why + ": " + obstacles);
    }

    private void picture(String newest) throws Exception {
        VcsProjectLog log = VcsProjectLog.getInstance(project);
        VcsLogManager manager = (VcsLogManager) BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (scope, c) -> log.init(true, c));
        MainVcsLogUi[] ui = {null};
        ApplicationManager.getApplication().invokeAndWait(() -> ui[0] = manager.createLogUi("probe", VcsLogFilterObject.collection()));
        probe.check(ui[0].getClass().getName().contains("BranchLog"), "the Log is " + ui[0].getClass().getName());
        JComponent all = ui[0].getMainComponent();
        Tree tree = UIUtil.findComponentOfType(all, Tree.class);
        // Rider only fills a Log that is on screen.
        ApplicationManager.getApplication().invokeAndWait(() -> ui[0].getRefresher().setValid(true, true));
        probe.check(within(15, () -> onScreen(() -> tree != null && tree.getRowCount() > 3 && ui[0].getDataPack().getVisibleGraph().getVisibleCommitCount() > 5)), "the Log and its tree have rows");
        draw(all, 1500, 620, "log.png");
        Thread.sleep(1500);
        ApplicationManager.getApplication().invokeAndWait(() -> {
            var columns = ui[0].getTable().getColumnModel();
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < columns.getColumnCount(); i++) b.append(columns.getColumn(i).getWidth()).append(' ').append(ui[0].getTable().getValueAt(0, i)).append("; ");
            probe.check(ui[0].getTable().getValueAt(0, 1).toString().length() > 0, "table " + ui[0].getTable().getWidth() + ": " + b);
        });
        draw(all, 1500, 620, "log.png");
        menus(all, tree, newest);
        select(tree, newest);
        ApplicationManager.getApplication().invokeAndWait(() -> {
            var enter = tree.getActionForKeyStroke(KeyStroke.getKeyStroke("ENTER"));
            enter.actionPerformed(new java.awt.event.ActionEvent(tree, 0, ""));
        });
        probe.check(ui[0].getFilterUi().getFilters().toString().contains(newest), "Enter in the tree filters the Log: " + ui[0].getFilterUi().getFilters());
        Thread.sleep(1500);
        draw(all, 1500, 620, "log-filtered.png");

        Class<?> dialog = Class.forName("com.byteplugins.plasticlog.NewBranchDialog", true, BranchOperations.class.getClassLoader());
        Method create = dialog.getDeclaredMethod("create", Project.class, String.class, int.class, java.util.Collection.class);
        create.setAccessible(true);
        JComponent[] content = {null};
        ApplicationManager.getApplication().invokeAndWait(() -> content[0] = ((com.intellij.openapi.ui.DialogWrapper) invoke(create, null, project, "/main/" + newest, 33, List.of())).getContentPane() instanceof JComponent c ? c : null);
        if (content[0] != null) draw(content[0], 520, 200, "dialog.png");
    }

    private void draw(JComponent c, int width, int height, String file) {
        ApplicationManager.getApplication().invokeAndWait(() -> {
            c.setSize(width, height);
            // A split pane needs a second round once its parts have a size.
            for (int i = 0; i < 3; i++) lay(c);
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = image.createGraphics();
            c.printAll(g);
            g.dispose();
            try {
                ImageIO.write(image, "png", pictures.resolve(file).toFile());
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    private static void lay(Component c) {
        c.doLayout();
        if (c instanceof Container x) for (Component child : x.getComponents()) lay(child);
    }

    /** What to press in the next dialog, and what to type before that; without it the dialog is just closed. */
    volatile String press, type;

    private boolean answered(Component c) {
        if (press == null) return false;
        if (type != null) for (javax.swing.text.JTextComponent t : UIUtil.findComponentsOfType((JComponent) ((javax.swing.RootPaneContainer) c).getContentPane(), javax.swing.text.JTextComponent.class)) if (t.isEditable()) t.setText(type);
        for (javax.swing.JButton b : UIUtil.findComponentsOfType((JComponent) ((javax.swing.RootPaneContainer) c).getContentPane(), javax.swing.JButton.class))
            if (press.equals(b.getText()) && b.isEnabled()) {
                press = type = null;
                b.doClick();
                return true;
            }
        return false;
    }

    /** Records every dialog and closes it; nobody else would. */
    private void watch() {
        Thread t = new Thread(() -> {
            while (true) {
                for (Window w : Window.getWindows()) {
                    if (!(w instanceof Dialog d) || !d.isShowing()) continue;
                    // On the UI thread and once: it may be half built when it is seen here.
                    ApplicationManager.getApplication().invokeAndWait(() -> {
                        if (!d.isShowing()) return;
                        dialogs.add(d.getTitle() + ": " + texts(d));
                        if (!answered(d)) d.dispose();
                    }, com.intellij.openapi.application.ModalityState.any());
                }
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "dialog watch");
        t.setDaemon(true);
        t.start();
    }

    private static String texts(Component c) {
        StringBuilder b = new StringBuilder();
        if (c instanceof javax.swing.text.JTextComponent t) b.append(t.getText().replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ")).append(' ');
        else if (c instanceof javax.swing.JLabel l && l.getText() != null) b.append(l.getText()).append(' ');
        else if (c instanceof javax.swing.AbstractButton k && k.getText() != null) b.append('[').append(k.getText()).append("] ");
        if (c instanceof Container x) for (Component child : x.getComponents()) b.append(texts(child));
        return b.toString();
    }

    /** As Rider shows them: what is invisible is left out, "-" marks what cannot be chosen. */
    private static List<String> expand(com.intellij.openapi.actionSystem.ActionGroup group, Component over) {
        return expand(group, over, "PlasticLog.BranchTree");
    }

    static List<String> expand(com.intellij.openapi.actionSystem.ActionGroup group, Component over, String place) {
        var looks = new com.intellij.openapi.actionSystem.impl.PresentationFactory();
        List<String> out = new CopyOnWriteArrayList<>();
        ApplicationManager.getApplication().invokeAndWait(() -> {
            var context = com.intellij.openapi.actionSystem.impl.Utils.createAsyncDataContext(over);
            for (AnAction a : com.intellij.openapi.actionSystem.impl.Utils.expandActionGroup(group, looks, context, place, com.intellij.openapi.actionSystem.ActionUiKind.POPUP))
                if (!(a instanceof Separator)) out.add((looks.getPresentation(a).isEnabled() ? "" : "-") + looks.getPresentation(a).getText());
        });
        return out;
    }

    private void menus(JComponent all, Tree tree, String newest) {
        var menu = (com.intellij.openapi.actionSystem.ActionGroup) tree.getClientProperty("plasticlog.menu");
        var side = UIUtil.findComponentsOfType(all, com.intellij.openapi.actionSystem.impl.ActionToolbarImpl.class).stream().filter(t -> t.getPlace().equals("PlasticLog.BranchTree")).findFirst().orElseThrow();
        select(tree, newest);
        List<String> other = expand(menu, tree), buttons = expand(side.getActionGroup(), tree);
        probe.check(other.containsAll(List.of("Show Only This Branch", "Switch to This Branch", "New Branch from This...", "Merge into Current Branch", "Add to Favorites")), "menu of another branch: " + other);
        probe.check(buttons.contains("New Branch from the Selected One...") && buttons.contains("Show or Hide Branches"), "buttons beside the tree: " + buttons);
        select(tree, "main");
        List<String> current = expand(menu, tree);
        probe.check(current.contains("-Switch to This Branch") && current.contains("-Merge into Current Branch") && current.contains("New Branch from This..."), "menu of the current branch: " + current);
        ApplicationManager.getApplication().invokeAndWait(tree::clearSelection);
        probe.check(expand(menu, tree).isEmpty() && expand(side.getActionGroup(), tree).contains("-New Branch from the Selected One..."), "nothing selected: nothing to do");
    }

    private static void select(Tree tree, String label) {
        ApplicationManager.getApplication().invokeAndWait(() -> {
            for (int i = 0; i < tree.getRowCount(); i++) if (tree.getPathForRow(i).getLastPathComponent().toString().equals(label)) tree.setSelectionRow(i);
        });
    }

    private void silent() {
        confirm(VcsShowConfirmationOption.Value.DO_NOTHING_SILENTLY);
    }

    private void asking() {
        confirm(VcsShowConfirmationOption.Value.SHOW_CONFIRMATION);
    }

    private void confirm(VcsShowConfirmationOption.Value v) {
        for (VcsConfiguration.StandardConfirmation c : List.of(VcsConfiguration.StandardConfirmation.ADD, VcsConfiguration.StandardConfirmation.REMOVE))
            ProjectLevelVcsManager.getInstance(project).getStandardConfirmation(c, vcs).setValue(v);
    }

    /** Leaves the official plugin's file listener time to react before asking cm. */
    private void clean(String when) throws Exception {
        Thread.sleep(1000);
        List<String> left = cm("status", ws.toString(), "--short", "--added", "--checkout", "--changed", "--deleted", "--localdeleted", "--moved", "--localmoved").lines().filter(l -> l.contains(dir)).toList();
        probe.check(left.isEmpty(), "no pending changes " + when + ": " + left);
    }

    private boolean on(String branch) throws Exception {
        return branch.equals(Workspaces.branch(ws));
    }

    private static boolean onScreen(BooleanSupplier test) {
        boolean[] answer = {false};
        ApplicationManager.getApplication().invokeAndWait(() -> answer[0] = test.getAsBoolean());
        return answer[0];
    }

    private void button(String newest) {
        AnAction widget = ActionManager.getInstance().getAction("PlasticLog.BranchWidget");
        AnActionEvent e = AnActionEvent.createFromAnAction(widget, null, "MainToolbar", d -> CommonDataKeys.PROJECT.is(d) ? project : null);
        widget.update(e);
        probe.check(e.getPresentation().isVisible() && "main".equals(e.getPresentation().getText()), "the toolbar button says " + e.getPresentation().getText());
        try {
            Method popup = Class.forName("com.byteplugins.plasticlog.BranchActions", true, BranchOperations.class.getClassLoader()).getDeclaredMethod("popup", Project.class);
            popup.setAccessible(true);
            List<String> texts = java.util.Arrays.stream(((DefaultActionGroup) popup.invoke(null, project)).getChildActionsOrStubs()).map(a -> a instanceof Separator s ? "--" + s.getText() : a.getTemplatePresentation().getText()).toList();
            probe.check(texts.subList(0, 3).equals(List.of("Update Project", "Fetch", "New Branch...")) && texts.contains("--Current") && texts.indexOf("/main") == 4 && texts.contains("/main/" + newest), "its popup: " + texts);
        } catch (ReflectiveOperationException x) {
            throw new IllegalStateException(x);
        }
    }

    static boolean within(int seconds, BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < seconds * 10; i++, Thread.sleep(100)) if (done.getAsBoolean()) return true;
        return done.getAsBoolean();
    }

    static Object invoke(Method m, Object on, Object... args) {
        try {
            return m.invoke(on, args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static String cm(String... args) throws Exception {
        List<String> command = new java.util.ArrayList<>(List.of("cm"));
        command.addAll(List.of(args));
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        p.getOutputStream().close();
        String out = new String(p.getInputStream().readAllBytes());
        p.waitFor();
        return out;
    }

    /** What the workspace's own files say, read by the core. */
    private static final class Workspaces {
        static String branch(Path ws) throws Exception {
            return com.byteplugins.plasticlog.core.Workspace.read(ws).branch();
        }

        static int changeset(Path ws) throws Exception {
            return com.byteplugins.plasticlog.core.Workspace.read(ws).changeset();
        }
    }
}
