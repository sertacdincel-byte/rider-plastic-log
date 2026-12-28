package com.byteplugins.plasticlog;

import com.byteplugins.plasticlog.core.Changeset;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.mock.MockApplication;
import com.intellij.mock.MockProject;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.actions.VcsContextFactory;
import com.intellij.openapi.vcs.changes.ByteBackedContentRevision;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.history.VcsFileRevision;
import com.intellij.openapi.vcs.history.VcsFileRevisionEx;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.peer.impl.VcsContextFactoryImpl;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.vcs.log.Hash;
import com.intellij.vcs.log.TimedVcsCommit;
import com.intellij.vcs.log.VcsCommitMetadata;
import com.intellij.vcs.log.VcsFullCommitDetails;
import com.intellij.vcs.log.VcsLogFilter;
import com.intellij.vcs.log.VcsLogProvider;
import com.intellij.vcs.log.VcsRef;
import com.intellij.vcs.log.graph.PermanentGraph;
import com.intellij.vcs.log.graph.impl.facade.PermanentGraphImpl;
import com.intellij.vcs.log.visible.filters.VcsLogFilterObject;
import com.intellij.vcsUtil.VcsUtil;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Runs the provider with Rider's own graph and filter classes, without Rider: ProviderCheck <workspace>. Reads only. */
public final class ProviderCheck {
    private static int problems;
    private static VirtualFile root;
    private static PlasticLogProvider provider;

    public static void main(String[] args) throws Exception {
        System.setProperty("idea.system.path", Files.createTempDirectory("plasticlog-system").toString());
        System.setProperty("java.awt.headless", "true");
        String path = Path.of(args[0]).toString().replace('\\', '/');
        Disposable all = Disposer.newDisposable();
        MockApplication app = new MockApplication(all);
        ApplicationManager.setApplication(app, all);
        app.registerService(VcsContextFactory.class, new VcsContextFactoryImpl());
        MockProject project = new MockProject(app.getPicoContainer(), all);
        project.registerService(LogRepositories.class, new LogRepositories());
        project.registerService(PropertiesComponent.class, settings());
        root = new LightVirtualFile("root") {
            @Override
            public String getPath() {
                return path;
            }
        };
        provider = new PlasticLogProvider(project);

        VcsLogProvider.DetailedLogData first = provider.readFirstBlock(root, () -> 300);
        List<TimedVcsCommit> commits = new ArrayList<>();
        Set<VcsRef> refs = provider.readAllHashes(root, commits::add).getRefs();
        check(first.getCommits().size() == 300 && first.getCommits().stream().map(VcsCommitMetadata::getId).toList().equals(commits.subList(0, 300).stream().map(TimedVcsCommit::getId).toList()), "the first block is the start of the whole log");
        Set<Hash> known = new HashSet<>();
        commits.forEach(c -> known.add(c.getId()));
        check(refs.stream().allMatch(r -> known.contains(r.getCommitHash())), refs.size() + " references point into the log");
        VcsRef head = refs.stream().filter(r -> r.getType() == PlasticRefs.HEAD).findFirst().orElseThrow();
        check(refs.stream().filter(r -> r.getType() == PlasticRefs.HEAD).count() == 1, "one HEAD, at " + head.getCommitHash().toShortString());

        Set<Hash> heads = new HashSet<>();
        refs.stream().filter(r -> r.getType().isBranch()).forEach(r -> heads.add(r.getCommitHash()));
        Map<Hash, VcsRef> byHash = new HashMap<>();
        refs.forEach(r -> byHash.put(r.getCommitHash(), r));
        long t = System.nanoTime();
        // Colours only matter on screen; whatever the graph asks for is answered with 0.
        Object colors = Proxy.newProxyInstance(ProviderCheck.class.getClassLoader(), new Class<?>[]{Class.forName("com.intellij.vcs.log.graph.api.printer.GraphColorGetterFactory")}, (p, m, a) -> null);
        var newInstance = java.util.Arrays.stream(PermanentGraphImpl.class.getMethods()).filter(m -> m.getName().equals("newInstance")).findFirst().orElseThrow();
        java.util.Comparator<Hash> layout = java.util.Comparator.comparing(byHash::get, java.util.Comparator.nullsLast(provider.getReferenceManager().getBranchLayoutComparator()));
        PermanentGraph<?> graph = (PermanentGraph<?>) newInstance.invoke(null, commits, colors, layout, heads);
        check(graph.getAllCommits().size() == commits.size(), "Rider's graph takes all " + commits.size() + " commits, " + (System.nanoTime() - t) / 1_000_000 + " ms");

        Map<Hash, VcsCommitMetadata> details = new HashMap<>();
        provider.readMetadata(root, commits.stream().map(c -> c.getId().asString()).toList(), d -> details.put(d.getId(), d));
        check(details.size() == commits.size() && details.values().stream().noneMatch(d -> d.getSubject().isBlank() || d.getAuthor().getName().isBlank()), "every row has a subject and an author");

        String current = provider.getCurrentBranch(root);
        branches(refs, current);
        List<TimedVcsCommit> onBranch = filter(-1, VcsLogFilterObject.fromBranch(current));
        check(onBranch.getFirst().getId().equals(ref(refs, current).getCommitHash()) && onBranch.size() < commits.size(), "branch filter: " + onBranch.size());
        String parentBranch = current.substring(0, current.lastIndexOf('/'));
        List<TimedVcsCommit> range = filter(-1, VcsLogFilterObject.fromRange(parentBranch, current));
        Set<Hash> onParent = new HashSet<>();
        filter(-1, VcsLogFilterObject.fromBranch(parentBranch)).forEach(c -> onParent.add(c.getId()));
        check(range.stream().noneMatch(c -> onParent.contains(c.getId())) && range.size() == onBranch.stream().filter(c -> !onParent.contains(c.getId())).count(), "range filter: " + range.size());
        VcsCommitMetadata newest = details.get(commits.getFirst().getId());
        List<TimedVcsCommit> byUser = filter(-1, VcsLogFilterObject.fromUser(newest.getAuthor(), Set.of(newest.getAuthor())));
        check(byUser.size() == details.values().stream().filter(d -> d.getAuthor().equals(newest.getAuthor())).count(), "user filter: " + byUser.size());
        long week = newest.getCommitTime() - 7L * 24 * 3600 * 1000;
        check(filter(-1, VcsLogFilterObject.fromDates(week, 0)).size() == commits.stream().filter(c -> c.getTimestamp() >= week).count(), "date filter");
        check(filter(-1, VcsLogFilterObject.fromPattern("MERGE", false, false)).size() > 100, "text filter");
        String number = String.valueOf(Changeset.idOf(newest.getId().asString()));
        check(filter(-1, VcsLogFilterObject.fromPattern(number, false, false)).stream().anyMatch(c -> c.getId().equals(newest.getId())), "a changeset number in the text filter");
        check(filter(-1, VcsLogFilterObject.fromParentCount(2, null)).stream().allMatch(c -> c.getParents().size() > 1), "merges only");
        check(filter(7).size() == 7, "limit");
        check(newest.getId().equals(provider.resolveReference("cs:" + number, root)) && provider.resolveReference("nonsense", root) == null && head.getCommitHash().equals(provider.resolveReference("HEAD", root)), "go to a changeset, a branch or nothing");
        check(provider.getContainingBranches(root, ref(refs, current).getCommitHash()).contains(current), "containing branches");
        check(!provider.getCurrentUser(root).getName().isBlank(), "current user");

        List<VcsFullCommitDetails> full = new ArrayList<>();
        List<String> some = commits.stream().limit(8).map(c -> c.getId().asString()).toList();
        provider.readFullDetails(root, some, full::add);
        check(full.stream().map(d -> d.getId().asString()).toList().equals(some), "details come in the order asked for");
        // Not a merge: one that takes a file over unchanged is not part of the file's history, in git as well.
        VcsFullCommitDetails plain = full.stream().filter(d -> d.getParents().size() == 1 && d.getChanges().stream().anyMatch(ProviderCheck::edited)).findFirst().orElseThrow();
        Change change = plain.getChanges().stream().filter(ProviderCheck::edited).findFirst().orElseThrow();
        byte[] before = ((ByteBackedContentRevision) change.getBeforeRevision()).getContentAsBytes(), after = ((ByteBackedContentRevision) change.getAfterRevision()).getContentAsBytes();
        check(before.length > 0 && after.length > 0 && !java.util.Arrays.equals(before, after), "both sides of " + change.getType() + " " + change.getAfterRevision().getFile().getName() + " " + change.getBeforeRevision().getRevisionNumber() + " -> " + change.getAfterRevision().getRevisionNumber());

        // The path filter against the files of the changesets opened above, for the changed file and its folder.
        FilePath file = change.getAfterRevision().getFile();
        FilePath folder = VcsUtil.getFilePath(file.getPath().substring(0, file.getPath().lastIndexOf('/')), true);
        Hash owner = plain.getId();
        for (FilePath p : List.of(file, folder)) {
            List<TimedVcsCommit> l = filter(-1, VcsLogFilterObject.fromPaths(List.of(p)));
            check(!l.isEmpty() && l.size() < commits.size() && l.stream().anyMatch(c -> c.getId().equals(owner)), "path filter " + p.getName() + ": " + l.size());
        }

        // Show History: a file, and a folder the way Rider opens it, as a Log of the loaded branch.
        t = System.nanoTime();
        List<VcsFileRevision> rows = new ArrayList<>();
        long[] firstRow = {0};
        long from = t;
        provider.fileHistory(root, file, owner, VcsLogFilterObject.collection(), r -> {
            if (rows.isEmpty()) firstRow[0] = System.nanoTime() - from;
            rows.add(r);
        });
        check(rows.getFirst().getRevisionNumber().asString().equals(owner.asString()) && java.util.Arrays.equals(rows.getFirst().loadContent(), after), "history of " + file.getName() + ": " + rows.size() + " rows, the first after " + firstRow[0] / 1_000_000 + " ms, all after " + (System.nanoTime() - t) / 1_000_000 + " ms");
        check(rows.stream().allMatch(r -> known.contains(com.intellij.vcs.log.impl.HashImpl.build(r.getRevisionNumber().asString())) && !r.getAuthor().isBlank() && ((VcsFileRevisionEx) r).getPath() != null), "every row belongs to a commit of the Log");
        VcsFileRevision oldest = rows.getLast();
        check(oldest.loadContent().length > 0, "the oldest row, " + oldest.getRevisionNumber() + ", has content");
        List<TimedVcsCommit> below = filter(-1, VcsLogFilterObject.fromPaths(List.of(folder)), VcsLogFilterObject.fromBranch("HEAD"));
        check(!below.isEmpty() && below.size() < commits.size(), "history of folder " + folder.getName() + ": " + below.size());
        check(provider.getDiffHandler() != null && Boolean.TRUE.equals(provider.getPropertyValue(com.intellij.vcs.log.VcsLogProperties.SUPPORTS_LOG_DIRECTORY_HISTORY)), "file and folder history are offered");
        java.util.Collection<Change> compared = ((PlasticDiffHandler) provider.getDiffHandler()).changes(root, List.of(file), plain.getParents().getFirst(), owner);
        check(compared.size() == 1 && java.util.Arrays.equals(((ByteBackedContentRevision) compared.iterator().next().getBeforeRevision()).getContentAsBytes(), before), "comparing two changesets for one file");

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (VcsRef r : refs) provider.getReferenceManager().serialize(new DataOutputStream(out), r.getType());
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(out.toByteArray()));
        for (VcsRef r : refs) if (provider.getReferenceManager().deserialize(in) != r.getType()) check(false, "reference types survive the cache");
        check(provider.getReferenceManager().groupForTable(refs, true, true).size() == 1 && provider.getReferenceManager().groupForTable(refs, false, true).size() == refs.size(), "reference groups");
        try {
            provider.readMetadata(root, List.of("9".repeat(8) + "0".repeat(32)), d -> {});
            check(false, "an unknown changeset is an error");
        } catch (com.intellij.openapi.vcs.VcsException e) {
            check(true, "an unknown changeset is an error: " + e.getMessage());
        }
        System.out.println(problems == 0 ? "OK" : problems + " PROBLEMS");
        System.exit(problems == 0 ? 0 : 1);
    }

    /** Everything a switch looks at before it starts; the switch itself is only tried in a throwaway repository. */
    private static void branches(Set<VcsRef> refs, String current) throws Exception {
        List<String> names = refs.stream().filter(r -> r.getType() == PlasticRefs.BRANCH).map(VcsRef::getName).toList();
        var top = BranchTree.build(Map.of(root, names), "", b -> b.equals(current));
        Set<String> shown = new HashSet<>();
        int depth = 0;
        for (var e = top.depthFirstEnumeration(); e.hasMoreElements(); ) {
            var n = (javax.swing.tree.DefaultMutableTreeNode) e.nextElement();
            depth = Math.max(depth, n.getLevel());
            if (n.getUserObject() instanceof BranchTree.Item i) shown.add(i.branch());
        }
        check(shown.containsAll(names) && shown.size() == names.size() + 1, "the tree has all " + names.size() + " branches and HEAD, " + depth + " levels");
        String part = current.substring(current.lastIndexOf('/') + 1);
        var found = BranchTree.build(Map.of(root, names), part, b -> false);
        check(found.getDepth() >= current.chars().filter(c -> c == '/').count() && found.getChildCount() == 1, "searching the tree for the current branch");

        LogRepositories.Root r = new LogRepositories().root(root);
        long t = System.nanoTime();
        var pending = com.byteplugins.plasticlog.core.Branches.pending(LogRepositories.Root.cm(), r.path());
        System.out.println("        " + pending.size() + " local changes and unversioned items, " + (System.nanoTime() - t) / 1_000_000 + " ms");
        var s = r.snapshot();
        int loaded = r.workspace().changeset();
        String far = names.stream().max(java.util.Comparator.comparingInt(b -> Math.abs(s.branches.get(b) - loaded))).orElseThrow();
        t = System.nanoTime();
        var changes = r.repository().between(loaded, s.branches.get(far), LogRepositories.CHECK);
        long cm = (System.nanoTime() - t) / 1_000_000;
        t = System.nanoTime();
        var obstacles = com.byteplugins.plasticlog.core.Branches.obstacles(LogRepositories.Root.cm(), r.path(), r.workspace().repository(), loaded, pending, changes);
        check(changes.size() > 0, "the farthest branch differs in " + changes.size() + " items, " + cm + " ms; " + obstacles.size() + " of " + pending.size() + " local ones in the way, " + (System.nanoTime() - t) / 1_000_000 + " ms");
    }

    private static List<TimedVcsCommit> filter(int max, VcsLogFilter... filters) throws Exception {
        return provider.getCommitsMatchingFilter(root, VcsLogFilterObject.collection(filters), PermanentGraph.Options.Default, max);
    }

    private static boolean edited(Change c) {
        return c.getBeforeRevision() != null && c.getAfterRevision() != null;
    }

    private static VcsRef ref(Set<VcsRef> refs, String name) {
        return refs.stream().filter(r -> r.getName().equals(name)).findFirst().orElseThrow();
    }

    private static PropertiesComponent settings() {
        return new PropertiesComponent() {
            private final Map<String, String> values = new HashMap<>();
            @Override public void unsetValue(String name) { values.remove(name); }
            @Override public boolean isValueSet(String name) { return values.containsKey(name); }
            @Override public String getValue(String name) { return values.get(name); }
            @Override public void setValue(String name, String value) { values.put(name, value); }
            @Override public void setValue(String name, String value, String defaultValue) { values.put(name, value); }
            @Override public void setValue(String name, float value, float defaultValue) { values.put(name, "" + value); }
            @Override public void setValue(String name, int value, int defaultValue) { values.put(name, "" + value); }
            @Override public void setValue(String name, boolean value, boolean defaultValue) { values.put(name, "" + value); }
            @Override public String[] getValues(String name) { return null; }
            @Override public void setValues(String name, String[] v) {}
            @Override public List<String> getList(String name) { return null; }
            @Override public void setList(String name, java.util.Collection<String> v) {}
            @Override public boolean updateValue(String name, boolean v) { return false; }
        };
    }

    private static void check(boolean ok, String what) {
        if (!ok) problems++;
        System.out.println((ok ? "ok      " : "PROBLEM ") + what);
    }
}
