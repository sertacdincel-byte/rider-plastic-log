package com.byteplugins.plasticlog;

import com.intellij.icons.AllIcons;
import com.intellij.ide.CommonActionsManager;
import com.intellij.ide.DefaultTreeExpander;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.ide.util.treeView.TreeState;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.ColoredTreeCellRenderer;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.DoubleClickListener;
import com.intellij.ui.IdeBorderFactory;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.PopupHandler;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.SideBorder;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.ui.tree.TreeUtil;
import com.intellij.vcs.log.VcsLogBranchLikeFilter;
import com.intellij.vcs.log.VcsLogFilterCollection;
import com.intellij.vcs.log.VcsRef;
import com.intellij.vcs.log.data.DataPackChangeListener;
import com.intellij.vcs.log.data.VcsLogData;
import com.intellij.vcs.log.data.VcsLogGraphData;
import com.intellij.vcs.log.impl.VcsLogNavigationUtil;
import com.intellij.vcs.log.ui.MainVcsLogUi;
import com.intellij.vcs.log.visible.filters.VcsLogFilterObject;
import com.intellij.vcs.log.visible.filters.VcsLogFiltersKt;

import java.awt.BorderLayout;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.event.DocumentEvent;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;

/** The branches of the repository left of the Log, as they lie below each other in Plastic. */
final class BranchTree {
    /** {@code branch}: the full name; "HEAD" for what is loaded, null for a workspace's own node. */
    record Item(VirtualFile root, String branch, String label) {
        @Override
        public String toString() {
            return label;
        }

        private boolean real() {
            return branch != null && !branch.equals(HEAD);
        }
    }

    private static final String HEAD = "HEAD";
    /** Where the tests find the menu. */
    private static final String MENU = "plasticlog.menu";
    private static final String HIDDEN = "plasticlog.branches.hidden";

    private final Project project;
    private final MainVcsLogUi log;
    private final BranchOperations operations;
    private final PlasticRefs refs;
    private final Tree tree = new Tree(new DefaultTreeModel(new DefaultMutableTreeNode()));
    private final SearchTextField search = new SearchTextField(false);
    private Map<VirtualFile, Collection<String>> branches = Map.of();

    private BranchTree(VcsLogData data, MainVcsLogUi log) {
        this.project = data.getProject();
        this.log = log;
        this.operations = BranchOperations.of(project);
        this.refs = new PlasticRefs(project, null);
    }

    /** The Log with the tree beside it. */
    static JComponent around(JComponent main, VcsLogData data, MainVcsLogUi log, Disposable parent) {
        BranchTree t = new BranchTree(data, log);
        DataPackChangeListener changed = t::show;
        data.addDataPackChangeListener(changed);
        Disposer.register(parent, () -> data.removeDataPackChangeListener(changed));
        JComponent both = t.layout(main);
        t.show(data.getGraphData());
        return both;
    }

    private JComponent layout(JComponent main) {
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        // A double click shows the branch in the Log; the arrow opens the node.
        tree.setToggleClickCount(0);
        tree.getSelectionModel().setSelectionMode(TreeSelectionModel.DISCONTIGUOUS_TREE_SELECTION);
        tree.getEmptyText().setText("No branches");
        tree.setCellRenderer(new Renderer());
        new DoubleClickListener() {
            @Override
            protected boolean onDoubleClick(MouseEvent e) {
                if (tree.getPathForLocation(e.getX(), e.getY()) == null) return false;
                filter();
                return true;
            }
        }.installOn(tree);
        tree.registerKeyboardAction(e -> filter(), KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), JComponent.WHEN_FOCUSED);
        ActionGroup menu = new ActionGroup() {
            @Override
            public ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.EDT;
            }

            @Override
            public AnAction[] getChildren(com.intellij.openapi.actionSystem.AnActionEvent e) {
                return menu().toArray(AnAction[]::new);
            }
        };
        PopupHandler.installPopupMenu(tree, menu, "PlasticLog.BranchTree");
        tree.putClientProperty(MENU, menu);
        search.getTextEditor().getEmptyText().setText("Branch");
        search.addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(DocumentEvent e) {
                rebuild();
            }
        });

        JPanel side = new JPanel(new BorderLayout());
        search.setBorder(IdeBorderFactory.createBorder(SideBorder.BOTTOM));
        side.add(search, BorderLayout.NORTH);
        side.add(ScrollPaneFactory.createScrollPane(tree, true), BorderLayout.CENTER);

        OnePixelSplitter splitter = new OnePixelSplitter(false, "plasticlog.branches.width", 0.2f);
        splitter.setFirstComponent(side);
        splitter.setSecondComponent(main);
        PropertiesComponent settings = PropertiesComponent.getInstance(project);
        side.setVisible(!settings.getBoolean(HIDDEN, false));

        DefaultActionGroup buttons = new DefaultActionGroup();
        AnAction toggle = BranchActions.action("Show or Hide Branches", () -> true, () -> {
            side.setVisible(!side.isVisible());
            settings.setValue(HIDDEN, !side.isVisible());
            splitter.revalidate();
        });
        toggle.getTemplatePresentation().setIcon(AllIcons.Vcs.Branch);
        buttons.add(toggle);
        buttons.addSeparator();
        for (String id : List.of("PlasticLog.Update", "PlasticLog.Fetch")) buttons.add(ActionManager.getInstance().getAction(id));
        AnAction create = BranchActions.action("New Branch from the Selected One...", ActionUpdateThread.EDT, () -> only() != null, () -> BranchActions.newBranch(project, only().root, only().branch, -1));
        create.getTemplatePresentation().setIcon(AllIcons.General.Add);
        buttons.add(create);
        AnAction favorite = BranchActions.action("Add to or Remove from Favorites", ActionUpdateThread.EDT, () -> selected().stream().anyMatch(Item::real), this::toggleFavorite);
        favorite.getTemplatePresentation().setIcon(AllIcons.Nodes.Favorite);
        buttons.add(favorite);
        buttons.addSeparator();
        DefaultTreeExpander expander = new DefaultTreeExpander(tree);
        buttons.add(CommonActionsManager.getInstance().createExpandAllAction(expander, tree));
        buttons.add(CommonActionsManager.getInstance().createCollapseAllAction(expander, tree));
        ActionToolbar toolbar = ActionManager.getInstance().createActionToolbar("PlasticLog.BranchTree", buttons, false);
        toolbar.setTargetComponent(tree);
        toolbar.getComponent().setBorder(IdeBorderFactory.createBorder(SideBorder.RIGHT));

        JPanel all = new JPanel(new BorderLayout());
        all.add(toolbar.getComponent(), BorderLayout.WEST);
        all.add(splitter, BorderLayout.CENTER);
        return all;
    }

    private void show(VcsLogGraphData pack) {
        Map<VirtualFile, Collection<String>> now = new HashMap<>();
        for (Iterator<VcsRef> i = pack.getRefsModel().branches().iterator(); i.hasNext(); ) {
            VcsRef r = i.next();
            if (r.getType() == PlasticRefs.BRANCH) now.computeIfAbsent(r.getRoot(), k -> new TreeSet<>()).add(r.getName());
        }
        branches = now;
        rebuild();
    }

    private void rebuild() {
        DefaultTreeModel model = (DefaultTreeModel) tree.getModel();
        boolean first = ((DefaultMutableTreeNode) model.getRoot()).isLeaf();
        String text = search.getText().strip();
        TreeState state = TreeState.createOn(tree, (DefaultMutableTreeNode) model.getRoot());
        model.setRoot(build(branches, text, refs::favorite));
        if (!text.isEmpty()) TreeUtil.expandAll(tree);
        else if (first) reveal();
        else state.applyTo(tree);
    }

    /** Opens the top level and the way to the current branch. */
    private void reveal() {
        DefaultMutableTreeNode top = (DefaultMutableTreeNode) tree.getModel().getRoot();
        for (int i = 0; i < top.getChildCount(); i++) tree.expandPath(new TreePath(((DefaultMutableTreeNode) top.getChildAt(i)).getPath()));
        for (var e = top.depthFirstEnumeration(); e.hasMoreElements(); ) {
            DefaultMutableTreeNode n = (DefaultMutableTreeNode) e.nextElement();
            if (n.getUserObject() instanceof Item i && i.real() && i.branch.equals(operations.current(i.root))) tree.makeVisible(new TreePath(n.getPath()));
        }
    }

    /** Favorites come first among their siblings. With a text only the branches containing it remain, and those above them. */
    static DefaultMutableTreeNode build(Map<VirtualFile, ? extends Collection<String>> branches, String text, Predicate<String> favorite) {
        DefaultMutableTreeNode top = new DefaultMutableTreeNode();
        List<VirtualFile> roots = new ArrayList<>(branches.keySet());
        roots.sort(Comparator.comparing(VirtualFile::getPath));
        for (VirtualFile root : roots) {
            DefaultMutableTreeNode under = top;
            if (roots.size() > 1) top.add(under = new DefaultMutableTreeNode(new Item(root, null, root.getName())));
            if (text.isEmpty()) under.add(new DefaultMutableTreeNode(new Item(root, HEAD, "HEAD (Current Branch)")));
            Map<String, TreeSet<String>> children = new TreeMap<>();
            Comparator<String> order = Comparator.<String, Boolean>comparing(b -> !favorite.test(b)).thenComparing(String.CASE_INSENSITIVE_ORDER).thenComparing(Comparator.naturalOrder());
            for (String b : branches.get(root)) {
                if (!b.toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT))) continue;
                for (String at = b; !at.isEmpty(); ) {
                    String parent = at.substring(0, Math.max(0, at.lastIndexOf('/')));
                    children.computeIfAbsent(parent, k -> new TreeSet<>(order)).add(at);
                    at = parent;
                }
            }
            fill(under, root, "", children);
        }
        return top;
    }

    private static void fill(DefaultMutableTreeNode node, VirtualFile root, String branch, Map<String, TreeSet<String>> children) {
        for (String b : children.getOrDefault(branch, new TreeSet<>())) {
            DefaultMutableTreeNode n = new DefaultMutableTreeNode(new Item(root, b, b.substring(b.lastIndexOf('/') + 1)));
            node.add(n);
            fill(n, root, b, children);
        }
    }

    private List<Item> selected() {
        List<Item> out = new ArrayList<>();
        TreePath[] paths = tree.getSelectionPaths();
        if (paths != null) for (TreePath p : paths) if (((DefaultMutableTreeNode) p.getLastPathComponent()).getUserObject() instanceof Item i) out.add(i);
        return out;
    }

    private Item only() {
        List<Item> s = selected();
        return s.size() == 1 && s.getFirst().real() ? s.getFirst() : null;
    }

    private List<AnAction> menu() {
        List<AnAction> out = new ArrayList<>();
        List<Item> s = selected();
        if (s.stream().noneMatch(i -> i.branch != null)) return out;
        out.add(BranchActions.action(s.size() == 1 ? "Show Only This Branch" : "Show Only These Branches", () -> true, this::filter));
        out.add(BranchActions.action("Show All Branches", () -> true, () -> log.getFilterUi().setFilters(withoutBranches())));
        Item one = only();
        if (one != null) {
            out.addAll(BranchActions.forBranch(project, one.root, one.branch));
            out.add(BranchActions.action(refs.favorite(one.branch) ? "Remove from Favorites" : "Add to Favorites", () -> true, this::toggleFavorite));
        }
        return out;
    }

    private void toggleFavorite() {
        for (Item i : selected()) if (i.real()) refs.favorite(i.branch, !refs.favorite(i.branch));
        rebuild();
    }

    private VcsLogFilterCollection withoutBranches() {
        return VcsLogFiltersKt.without(log.getFilterUi().getFilters(), VcsLogBranchLikeFilter.class);
    }

    private void filter() {
        List<String> names = selected().stream().map(Item::branch).filter(java.util.Objects::nonNull).distinct().toList();
        if (names.isEmpty()) return;
        log.getFilterUi().setFilters(VcsLogFiltersKt.with(withoutBranches(), VcsLogFilterObject.fromBranches(names)));
    }

    private final class Renderer extends ColoredTreeCellRenderer {
        @Override
        public void customizeCellRenderer(JTree t, Object value, boolean selected, boolean expanded, boolean leaf, int row, boolean hasFocus) {
            if (!(((DefaultMutableTreeNode) value).getUserObject() instanceof Item i)) return;
            boolean current = i.real() && i.branch.equals(operations.current(i.root));
            if (i.branch == null) setIcon(AllIcons.Nodes.Folder);
            else setIcon(i.real() && refs.favorite(i.branch) ? AllIcons.Nodes.Favorite : current ? AllIcons.Vcs.Branch : AllIcons.Vcs.BranchNode);
            append(i.label, current ? SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES : SimpleTextAttributes.REGULAR_ATTRIBUTES);
            if (current) append("  current", SimpleTextAttributes.GRAYED_ATTRIBUTES);
            setToolTipText(i.branch);
        }
    }
}
