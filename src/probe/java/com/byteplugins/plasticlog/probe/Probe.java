package com.byteplugins.plasticlog.probe;

import com.byteplugins.plasticlog.CommitTab;
import com.intellij.ide.AppLifecycleListener;
import com.intellij.ide.impl.ProjectUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModernApplicationStarter;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.AbstractVcs;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.VcsDirectoryMapping;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.VcsShowConfirmationOption;
import com.intellij.openapi.vcs.changes.ByteBackedContentRevision;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangeListManager;
import com.intellij.openapi.vcs.changes.CommitContext;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.changes.InvokeAfterUpdateMode;
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager;
import com.intellij.openapi.vcs.changes.actions.ScheduleForAdditionAction;
import com.intellij.openapi.vcs.history.VcsFileRevision;
import com.intellij.openapi.vcs.history.VcsFileRevisionEx;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.vcs.commit.CommitModeManager;
import com.intellij.vcs.log.Hash;
import com.intellij.vcs.log.VcsLogFileHistoryHandler;
import com.intellij.vcs.log.VcsLogFileHistoryProvider;
import com.intellij.vcs.log.VcsLogProvider;
import com.intellij.vcs.log.impl.HashImpl;
import com.intellij.vcs.log.visible.filters.VcsLogFilterObject;
import com.intellij.vcsUtil.VcsUtil;
import kotlin.Unit;
import kotlin.coroutines.Continuation;

import java.io.PrintStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * plasticlogProbe <report> <workspace> <all|commit|history|branches|merges|shelves|menus|updates>: goes through what the Commit tab and Show History do, with Rider's own classes.
 * It checks in, so it only accepts a workspace of a repository "plasticlog-test-..." on the local server. The workspace needs an empty solution, probe.sln.
 */
public final class Probe extends ModernApplicationStarter {
    private PrintStream out;
    private int problems;

    @Override
    public boolean isHeadless() {
        return true;
    }

    @Override
    public Object start(List<String> args, Continuation<? super Unit> continuation) {
        int exit = 1;
        try (PrintStream report = new PrintStream(args.get(1), StandardCharsets.UTF_8)) {
            out = report;
            try {
                run(Path.of(args.get(2)), args.get(3), Path.of(args.get(1)).getParent());
            } catch (Throwable e) {
                problems++;
                e.printStackTrace(out);
            }
            out.println(problems == 0 ? "OK" : problems + " PROBLEMS");
            exit = problems == 0 ? 0 : 1;
        } catch (Exception e) {
            e.printStackTrace();
        }
        Runtime.getRuntime().halt(exit);
        return Unit.INSTANCE;
    }

    private void run(Path workspace, String part, Path pictures) throws Exception {
        String selector = Files.readString(workspace.resolve(".plastic/plastic.selector"));
        if (!selector.contains("\"plasticlog-test-") || !selector.contains("@local\"")) throw new IllegalArgumentException("not a throwaway workspace: " + workspace);
        classes();
        // What Rider sends before it opens a project; plugin.xml has to have us listening.
        ApplicationManager.getApplication().getMessageBus().syncPublisher(AppLifecycleListener.TOPIC).appFrameCreated(List.of());
        Project project = ProjectUtil.openOrImport(workspace.resolve("probe.sln"));
        check(project != null, "Rider opens probe.sln");
        ProjectLevelVcsManager manager = ProjectLevelVcsManager.getInstance(project);
        ApplicationManager.getApplication().invokeAndWait(() -> manager.setDirectoryMappings(List.of(new VcsDirectoryMapping(workspace.toString().replace('\\', '/'), "Unity Version Control"))));
        for (int i = 0; i < 100 && manager.getAllActiveVcss().length == 0; i++) Thread.sleep(100);
        AbstractVcs vcs = manager.findVcsByName("Unity Version Control");
        check(vcs.getClass().getSimpleName().equals("CommitTabVcs"), "version control: " + vcs.getClass().getName());
        Object mode = null;
        for (int i = 0; i < 50 && !String.valueOf(mode).contains("NonModal"); i++, Thread.sleep(100)) mode = CommitModeManager.getInstance(project).getCurrentCommitMode();
        check(String.valueOf(mode).contains("isCommitTwEnabled=true"), "commit mode: " + mode);

        // The official plugin asks about files that appear and disappear; nobody is there to answer.
        for (VcsConfiguration.StandardConfirmation c : List.of(VcsConfiguration.StandardConfirmation.ADD, VcsConfiguration.StandardConfirmation.REMOVE))
            manager.getStandardConfirmation(c, vcs).setValue(VcsShowConfirmationOption.Value.DO_NOTHING_SILENTLY);
        VirtualFile root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(workspace);
        if (!part.equals("branches") && !part.equals("merges") && !part.equals("shelves") && !part.equals("menus") && !part.equals("updates")) {
            if (!part.equals("history")) {
                commit(project, vcs, root, workspace);
                metas(project, vcs, root, workspace);
            }
            history(project, root, workspace);
            compare(project, root, workspace);
        }
        // The Commit tab's steps leave changes behind on purpose; a switch would rightly refuse.
        BranchProbe.cm("undo", workspace.toString(), "-r", "--silent");
        update(project, root);
        BranchProbe screen = new BranchProbe(this, project, vcs, root, workspace, pictures).listen();
        if (part.equals("merges")) new MergeProbe(this, project, vcs, root, workspace, screen).run();
        if (part.equals("updates")) new MergeProbe(this, project, vcs, root, workspace, screen).updates();
        if (part.equals("menus")) new MergeProbe(this, project, vcs, root, workspace, screen).menus();
        if (part.equals("shelves")) new MergeProbe(this, project, vcs, root, workspace, screen).shelvesAndLabels();
        if (part.equals("all") || part.equals("branches")) screen.run();
    }

    /** Loads every class of the plugin and what its members mention, as Rider would when it needs them. */
    private void classes() throws Exception {
        URL own = CommitTab.class.getResource("CommitTab.class");
        int n = 0;
        try (var jar = ((JarURLConnection) own.openConnection()).getJarFile()) {
            for (var e : java.util.Collections.list(jar.entries())) {
                if (!e.getName().endsWith(".class")) continue;
                try {
                    Class<?> c = Class.forName(e.getName().replace('/', '.').replaceAll("\\.class$", ""), true, CommitTab.class.getClassLoader());
                    c.getDeclaredMethods();
                    c.getDeclaredFields();
                    c.getDeclaredConstructors();
                    n++;
                } catch (LinkageError x) {
                    check(false, e.getName() + ": " + x);
                }
            }
        }
        check(n > 10, n + " classes load in Rider");
    }

    private void commit(Project project, AbstractVcs vcs, VirtualFile root, Path ws) throws Exception {
        String run = "probe " + System.currentTimeMillis();
        Path dir = Files.createDirectories(ws.resolve(run));
        for (String f : List.of("edit", "stay", "delete", "move")) Files.writeString(dir.resolve(f + ".txt"), unique());
        update(project, root);
        add(project, root, run + "/edit.txt", run + "/stay.txt", run + "/delete.txt", run + "/move.txt");
        List<String> first = checkin(project, vcs, changes(project, run), "Deneme: \u0131\u011f\u00fc\u015f\u00f6\u00e7 \u0130\n\n\"\u0130kinci\" sat\u0131r");
        check(first.equals(List.of()), "new files right after adding them: nothing left of " + first);

        // Everything done outside the IDE, as Unity or the Explorer would.
        Files.writeString(dir.resolve("edit.txt"), "changed\n");
        Files.writeString(dir.resolve("stay.txt"), "changed\n");
        Files.delete(dir.resolve("delete.txt"));
        Files.createDirectories(dir.resolve("\u015f\u011f\u0131 yeni"));
        Files.move(dir.resolve("move.txt"), dir.resolve("moved.txt"));
        Files.writeString(dir.resolve("\u015f\u011f\u0131 yeni/yes it's & #1.txt"), "y\n");
        Files.writeString(dir.resolve("\u015f\u011f\u0131 yeni/no.txt"), "n\n");
        update(project, root);
        add(project, root, run + "/\u015f\u011f\u0131 yeni/yes it's & #1.txt");
        List<Change> all = changes(project, run);
        for (Change c : all) out.println("        " + c.getType() + " " + name(c.getBeforeRevision()) + " -> " + name(c.getAfterRevision()));
        check(all.stream().map(c -> c.getType() + " " + name(c.getBeforeRevision())).toList().containsAll(List.of("DELETED delete.txt", "MOVED move.txt", "MODIFICATION edit.txt")), "a deleted, a moved and a changed file are listed");
        List<Change> wanted = all.stream().filter(c -> !name(c.getAfterRevision()).equals("stay.txt")).toList();
        List<String> left = checkin(project, vcs, wanted, "second");
        check(left.equals(List.of("stay.txt")), "only the unselected change is left: " + left);
        List<String> unversioned = ChangeListManager.getInstance(project).getUnversionedFilesPaths().stream().filter(p -> p.getPath().contains(run)).map(FilePath::getName).toList();
        check(unversioned.contains("no.txt"), "the unselected new file is still unversioned: " + unversioned);
        List<VcsException> none = vcs.getCheckinEnvironment().commit(wanted, "again", new CommitContext(), new HashSet<>());
        check(!none.isEmpty(), "a check-in that fails says why: " + none);
    }

    /** Unity's .meta files differ by little more than their guid, so Plastic pairs unrelated ones as moves. */
    private void metas(Project project, AbstractVcs vcs, VirtualFile root, Path ws) throws Exception {
        String run = "probe " + System.currentTimeMillis();
        Path dir = Files.createDirectories(ws.resolve(run));
        for (String f : List.of("a", "b", "c@Run")) Files.writeString(dir.resolve(f + ".fbx.meta"), meta());
        update(project, root);
        add(project, root, run + "/a.fbx.meta", run + "/b.fbx.meta", run + "/c@Run.fbx.meta");
        check(checkin(project, vcs, changes(project, run), "metas").isEmpty(), "three .meta files go in");
        Files.delete(dir.resolve("a.fbx.meta"));
        Files.delete(dir.resolve("b.fbx.meta"));
        for (String f : List.of("x", "y")) Files.writeString(dir.resolve(f + ".fbx.meta"), meta());
        update(project, root);
        rows(project, run, "gone a, b and new x, y");
        if (ChangeListManager.getInstance(project).getUnversionedFilesPaths().stream().anyMatch(p -> p.getPath().endsWith(run + "/x.fbx.meta"))) add(project, root, run + "/x.fbx.meta");
        rows(project, run, "x added");
        List<Change> x = changes(project, run).stream().filter(c -> name(c.getAfterRevision()).equals("x.fbx.meta")).toList();
        check(x.size() == 1, "one row for x");
        List<String> left = checkin(project, vcs, x, "only x");
        rows(project, run, "only x checked in");
        check(!left.contains("x.fbx.meta"), "x is not left behind: " + left);
        out.println("META " + run);
    }

    private static String meta() {
        return "fileFormatVersion: 2\nguid: " + java.util.UUID.randomUUID().toString().replace("-", "") + "\nModelImporter:\n  serializedVersion: 22200\n  internalIDToNameTable: []\n  externalObjects: {}\n  materials:\n    materialImportMode: 2\n  userData: \n  assetBundleName: \n";
    }

    private void rows(Project project, String run, String when) {
        out.println("        " + when + ":");
        for (Change c : changes(project, run)) out.println("          " + c.getType() + " " + name(c.getBeforeRevision()) + " -> " + name(c.getAfterRevision()));
        for (FilePath p : ChangeListManager.getInstance(project).getUnversionedFilesPaths()) if (p.getPath().contains(run)) out.println("          UNVERSIONED " + p.getName());
    }

    /** Plastic takes a new file for a moved one when it resembles a file that has disappeared. */
    static String unique() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 20; i++) b.append(java.util.UUID.randomUUID()).append('\n');
        return b.toString();
    }

    List<String> checkin(Project project, AbstractVcs vcs, List<Change> changes, String message) throws Exception {
        Set<String> feedback = new HashSet<>();
        List<VcsException> errors = vcs.getCheckinEnvironment().commit(changes, message, new CommitContext(), feedback);
        check(errors.isEmpty() && feedback.size() == 1, "check-in of " + changes.size() + " changes: " + errors + " " + feedback);
        String run = changes.isEmpty() ? "?" : (changes.getFirst().getAfterRevision() != null ? changes.getFirst().getAfterRevision() : changes.getFirst().getBeforeRevision()).getFile().getPath().replaceAll(".*/(probe \\d+).*", "$1");
        update(project, null);
        return changes(project, run).stream().map(c -> name(c.getAfterRevision() != null ? c.getAfterRevision() : c.getBeforeRevision())).toList();
    }

    void add(Project project, VirtualFile root, String... names) throws Exception {
        List<VirtualFile> files = new ArrayList<>();
        for (String n : names) files.add(root.findFileByRelativePath(n));
        // Rider only adds what it lists as unversioned, and leaves out the rest without a word.
        for (int i = 1; ; i++) {
            List<String> listed = ChangeListManager.getInstance(project).getUnversionedFilesPaths().stream().map(FilePath::getPath).toList();
            long unknown = files.stream().filter(f -> listed.stream().noneMatch(l -> f.getPath().equals(l) || f.getPath().startsWith(l + "/"))).count();
            if (unknown == 0) break;
            note(unknown + " of " + files.size() + " new files are not listed as unversioned yet; roots " + com.intellij.openapi.vcs.ProjectLevelVcsManager.getInstance(project).getAllVersionedRoots().length + ", read " + i + " times");
            if (i == 20) throw new IllegalStateException("Rider does not list the new files");
            Thread.sleep(500);
            if (i % 4 == 0) update(project, root);
        }
        boolean ok = ScheduleForAdditionAction.Manager.addUnversionedFilesToVcsInSync(project, ChangeListManager.getInstance(project).getDefaultChangeList(), files, null);
        check(ok, "adding " + names.length + " files as the Commit tab does");
        update(project, null);
    }

    void update(Project project, VirtualFile root) throws Exception {
        if (root != null) root.refresh(false, true);
        VcsDirtyScopeManager.getInstance(project).markEverythingDirty();
        CountDownLatch done = new CountDownLatch(1);
        ChangeListManager.getInstance(project).invokeAfterUpdate(false, done::countDown);
        if (!done.await(60, TimeUnit.SECONDS)) throw new IllegalStateException("the local changes were not read within a minute");
    }

    List<Change> changes(Project project, String run) {
        Collection<Change> all = ChangeListManager.getInstance(project).getAllChanges();
        return all.stream().filter(c -> (c.getAfterRevision() != null ? c.getAfterRevision() : c.getBeforeRevision()).getFile().getPath().contains(run)).toList();
    }

    private static String name(ContentRevision r) {
        return r == null ? "-" : r.getFile().getName();
    }

    private void history(Project project, VirtualFile root, Path ws) throws Exception {
        Path renamed = ws.resolve("src9/edit2.txt");
        FilePath file = VcsUtil.getFilePath(renamed.toString(), false), folder = VcsUtil.getFilePath(ws.resolve("src9").toString(), true);
        VcsLogFileHistoryProvider provider = project.getService(VcsLogFileHistoryProvider.class);
        for (int i = 0; i < 100 && !provider.canShowFileHistory(List.of(file), null); i++) Thread.sleep(100);
        if (!provider.canShowFileHistory(List.of(file), null)) {
            out.println("        the Log's data: " + com.intellij.vcs.log.impl.VcsProjectLog.getInstance(project).getDataManager());
            Thread.getAllStackTraces().forEach((t, trace) -> {
                if (t.getName().startsWith("AWT-EventQueue")) out.println("        " + t + "\n          " + String.join("\n          ", Arrays.stream(trace).limit(40).map(String::valueOf).toList()));
            });
        }
        check(provider.canShowFileHistory(List.of(file), null), "Show History of a file opens Rider's own tab");
        check(provider.canShowFileHistory(List.of(folder), null), "Show History of a folder opens Rider's own tab");
        VcsLogFileHistoryHandler handler = VcsLogFileHistoryHandler.getByVcs(project, new com.intellij.openapi.vcs.VcsKey("Unity Version Control"));
        List<VcsFileRevision> rows = new ArrayList<>();
        handler.collectHistory(root, file, null, VcsLogFilterObject.collection(VcsLogFilterObject.fromBranch("HEAD")), r -> {
            rows.add(r);
            return Unit.INSTANCE;
        });
        List<String> got = new ArrayList<>();
        for (VcsFileRevision r : rows) got.add(r.getRevisionNumber() + " " + ((VcsFileRevisionEx) r).getPath().getPath().substring(root.getPath().length()) + " " + r.loadContent().length);
        List<String> expected = List.of("cs:10 /src9/edit2.txt 47", "cs:8 /src/edit2.txt 45", "cs:7 /src/edit2.txt 43", "cs:2 /src/edit.txt 43", "cs:1 /src/edit.txt 35");
        VcsLogProvider log = VcsLogProvider.LOG_PROVIDER_EP.getExtensionList(project).stream().filter(p -> p.getSupportedVcs().getName().equals("Unity Version Control")).findFirst().orElseThrow();
        boolean same = true;
        for (VcsFileRevision r : rows) same &= Arrays.equals(r.loadContent(), ((ByteBackedContentRevision) log.getDiffHandler().createContentRevision(((VcsFileRevisionEx) r).getPath(), HashImpl.build(r.getRevisionNumber().asString()))).getContentAsBytes());
        check(same, "the diffs of the history tab have the content of its rows");
        check(got.equals(expected), "history through a renamed file and a renamed folder: " + got);
    }

    /** "Compare with Local" for a folder with an edited and a moved file, against a changeset before both. */
    @SuppressWarnings("unchecked")
    private void compare(Project project, VirtualFile root, Path ws) throws Exception {
        VcsLogProvider log = VcsLogProvider.LOG_PROVIDER_EP.getExtensionList(project).stream().filter(p -> p.getSupportedVcs().getName().equals("Unity Version Control")).findFirst().orElseThrow();
        Hash ten = log.resolveReference("cs:10", root);
        String edited = Files.readString(ws.resolve("src9/edit2.txt")), kept = Files.readString(ws.resolve("src9/keep.txt"));
        Files.writeString(ws.resolve("src9/edit2.txt"), edited + "local\n");
        Files.move(ws.resolve("src9/keep.txt"), ws.resolve("src9/kept.txt"));
        try {
            update(project, root);
            var changes = log.getDiffHandler().getClass().getDeclaredMethod("changes", VirtualFile.class, Collection.class, Hash.class, Hash.class);
            changes.setAccessible(true);
            List<String> got = new ArrayList<>();
            for (Change c : (Collection<Change>) changes.invoke(log.getDiffHandler(), root, List.of(VcsUtil.getFilePath(ws.resolve("src9").toString(), true)), ten, null)) {
                boolean differs = c.getBeforeRevision() == null || c.getAfterRevision() == null || c.getBeforeRevision().getFile().isDirectory() || !String.valueOf(c.getBeforeRevision().getContent()).equals(c.getAfterRevision().getContent()) || c.getType() == Change.Type.MOVED;
                got.add(c.getType() + " " + name(c.getBeforeRevision()) + " -> " + name(c.getAfterRevision()) + (differs ? "" : " (same content)"));
            }
            check(got.contains("MODIFICATION edit2.txt -> edit2.txt") && got.stream().anyMatch(s -> s.endsWith("keep.txt -> kept.txt")), "compared with the files on disk: " + got);
        } finally {
            Files.writeString(ws.resolve("src9/edit2.txt"), edited);
            Files.move(ws.resolve("src9/kept.txt"), ws.resolve("src9/keep.txt"));
        }
        VcsLogFileHistoryHandler handler = VcsLogFileHistoryHandler.getByVcs(project, new com.intellij.openapi.vcs.VcsKey("Unity Version Control"));
        List<Integer> sizes = new ArrayList<>();
        handler.collectHistory(root, VcsUtil.getFilePath(ws.resolve("sp/Model@Run.fbx").toString(), false), null, VcsLogFilterObject.collection(VcsLogFilterObject.fromBranch("HEAD")), r -> {
            try {
                sizes.add(r.loadContent().length);
            } catch (Exception e) {
                sizes.add(-1);
            }
            return Unit.INSTANCE;
        });
        check(sizes.equals(List.of(4)), "history and content of Model@Run.fbx: " + sizes);
    }

    void note(String what) {
        out.println("NOTE    " + what);
        out.flush();
    }

    void check(boolean ok, String what) {
        if (!ok) problems++;
        out.println((ok ? "ok      " : "PROBLEM ") + what);
        out.flush();
    }
}
