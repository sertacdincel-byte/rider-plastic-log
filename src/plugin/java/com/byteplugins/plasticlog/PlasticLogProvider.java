package com.byteplugins.plasticlog;

import com.byteplugins.plasticlog.core.Changeset;
import com.byteplugins.plasticlog.core.CmException;
import com.byteplugins.plasticlog.core.FileChange;
import com.byteplugins.plasticlog.core.Repository;
import com.byteplugins.plasticlog.core.Snapshot;
import com.byteplugins.plasticlog.core.Workspace;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.VcsKey;
import com.intellij.openapi.vcs.history.VcsFileRevision;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.Consumer;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.vcs.log.CommitId;
import com.intellij.vcs.log.Hash;
import com.intellij.vcs.log.TimedVcsCommit;
import com.intellij.vcs.log.VcsCommitMetadata;
import com.intellij.vcs.log.VcsFullCommitDetails;
import com.intellij.vcs.log.VcsLogBranchFilter;
import com.intellij.vcs.log.VcsLogDateFilter;
import com.intellij.vcs.log.VcsLogDiffHandler;
import com.intellij.vcs.log.VcsLogFilterCollection;
import com.intellij.vcs.log.VcsLogHashFilter;
import com.intellij.vcs.log.VcsLogParentFilter;
import com.intellij.vcs.log.VcsLogProperties;
import com.intellij.vcs.log.VcsLogProvider;
import com.intellij.vcs.log.VcsLogRangeFilter;
import com.intellij.vcs.log.VcsLogRefManager;
import com.intellij.vcs.log.VcsLogRefresher;
import com.intellij.vcs.log.VcsLogRevisionFilter;
import com.intellij.vcs.log.VcsLogStructureFilter;
import com.intellij.vcs.log.VcsLogTextFilter;
import com.intellij.vcs.log.VcsLogUserFilter;
import com.intellij.vcs.log.VcsRef;
import com.intellij.vcs.log.VcsUser;
import com.intellij.vcs.log.graph.PermanentGraph;
import com.intellij.vcs.log.impl.HashImpl;
import com.intellij.vcs.log.impl.LogDataImpl;
import com.intellij.vcs.log.impl.TimedVcsCommitImpl;
import com.intellij.vcs.log.impl.VcsCommitMetadataImpl;
import com.intellij.vcs.log.impl.VcsRefImpl;
import com.intellij.vcs.log.impl.VcsUserImpl;
import com.intellij.vcsUtil.VcsUtil;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** Shows the history of a Plastic repository in Rider's own Log. The official plugin stays the version control of the project. */
public final class PlasticLogProvider implements VcsLogProvider {
    /** The name the official plugin registers itself under. */
    private static final VcsKey VCS = new VcsKey("Unity Version Control");
    /** The Log reads the first commits and then everything; both must describe the same moment. */
    private static final long SAME_MOMENT_MILLIS = 60_000;

    private final LogRepositories repositories;
    private final PlasticRefs refs;
    private final PlasticDiffHandler diffs;
    private final Project project;

    public PlasticLogProvider(Project project) {
        repositories = project.getService(LogRepositories.class);
        refs = new PlasticRefs(project, this);
        diffs = new PlasticDiffHandler(project, repositories, this);
        this.project = project;
    }

    @Override
    public VcsKey getSupportedVcs() {
        return VCS;
    }

    /** Deprecated in favour of a Kotlin suspend function that calls this one by default. */
    @Override
    @SuppressWarnings("deprecation")
    public DetailedLogData readFirstBlock(VirtualFile root, Requirements requirements) throws VcsException {
        Snapshot s = repositories.root(root).snapshot(0);
        List<VcsCommitMetadata> first = new ArrayList<>();
        for (Changeset c : s.changesets.subList(0, Math.min(s.changesets.size(), Math.max(0, requirements.getCommitCount())))) first.add(metadata(root, s, c));
        return new LogDataImpl(refs(root, s), first);
    }

    @Override
    public LogData readAllHashes(VirtualFile root, Consumer<? super TimedVcsCommit> consumer) throws VcsException {
        Snapshot s = repositories.root(root).snapshot(SAME_MOMENT_MILLIS);
        Set<VcsUser> users = new HashSet<>();
        for (Changeset c : s.changesets) {
            users.add(user(c.owner()));
            consumer.consume(commit(s, c));
        }
        return new LogDataImpl(refs(root, s), users);
    }

    @Override
    public void readMetadata(VirtualFile root, List<String> hashes, Consumer<? super VcsCommitMetadata> consumer) throws VcsException {
        Snapshot s = containing(root, hashes);
        for (String h : hashes) consumer.consume(metadata(root, s, s.get(Changeset.idOf(h))));
    }

    @Override
    public void readFullDetails(VirtualFile root, List<String> hashes, Consumer<? super VcsFullCommitDetails> consumer) throws VcsException {
        Snapshot s = containing(root, hashes);
        try {
            Repository r = repositories.root(root).repository();
            List<Callable<List<FileChange>>> diffs = new ArrayList<>();
            for (String h : hashes) diffs.add(() -> r.changes(s.get(Changeset.idOf(h)), () -> {
                if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            }));
            List<List<FileChange>> changes = Repository.together(diffs, LogRepositories.CHECK);
            for (int i = 0; i < hashes.size(); i++) {
                Changeset c = s.get(Changeset.idOf(hashes.get(i)));
                VcsUser u = user(c.owner());
                consumer.consume(new PlasticDetails(hash(c), parents(s, c), c.time(), root, subject(s, c), u, s.message(c), PlasticRevision.changes(r, root, s.get(c.parent()), c, changes.get(i))));
            }
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
    }

    /** The history in memory, read again if it is too old to know all of these. */
    Snapshot containing(VirtualFile root, List<String> hashes) throws VcsException {
        Snapshot s = repositories.root(root).snapshot();
        if (unknown(s, hashes) != null) s = repositories.root(root).snapshot(0);
        String missing = unknown(s, hashes);
        if (missing != null) throw new VcsException("Changeset " + Changeset.idOf(missing) + " is no longer in the repository");
        return s;
    }

    private static String unknown(Snapshot s, List<String> hashes) {
        for (String h : hashes) {
            Changeset c = s.get(Changeset.idOf(h));
            if (c == null || !c.hash().equals(h)) return h;
        }
        return null;
    }

    @Override
    public List<TimedVcsCommit> getCommitsMatchingFilter(VirtualFile root, VcsLogFilterCollection filters, PermanentGraph.Options options, int max) throws VcsException {
        Snapshot s = repositories.root(root).snapshot();
        Predicate<Changeset> wanted = c -> true;
        Set<Integer> inside = inside(root, s, filters);
        if (inside != null) wanted = wanted.and(c -> inside.contains(c.id()));
        VcsLogHashFilter hashes = filters.get(VcsLogFilterCollection.HASH_FILTER);
        if (hashes != null) wanted = wanted.and(c -> hashes.getHashes().stream().anyMatch(h -> c.hash().startsWith(h) || Changeset.parse(h) == c.id()));
        VcsLogUserFilter users = filters.get(VcsLogFilterCollection.USER_FILTER);
        if (users != null) {
            Collection<VcsUser> names = users.getUsers(root);
            wanted = wanted.and(c -> names.contains(user(c.owner())));
        }
        VcsLogDateFilter date = filters.get(VcsLogFilterCollection.DATE_FILTER);
        if (date != null) {
            if (date.getAfter() != null) wanted = wanted.and(c -> c.time() >= date.getAfter().getTime());
            if (date.getBefore() != null) wanted = wanted.and(c -> c.time() <= date.getBefore().getTime());
        }
        VcsLogParentFilter parents = filters.get(VcsLogFilterCollection.PARENT_FILTER);
        if (parents != null) wanted = wanted.and(c -> s.parents(c.id()).size() >= parents.getMinParents() && s.parents(c.id()).size() <= parents.getMaxParents());
        VcsLogTextFilter text = filters.get(VcsLogFilterCollection.TEXT_FILTER);
        if (text != null) wanted = wanted.and(c -> text.matches(s.message(c)) || Changeset.parse(text.getText()) == c.id());
        VcsLogStructureFilter paths = filters.get(VcsLogFilterCollection.STRUCTURE_FILTER);
        if (paths != null) {
            Set<Integer> touching = touching(root, s, paths);
            if (touching != null) wanted = wanted.and(c -> touching.contains(c.id()));
        }

        List<TimedVcsCommit> out = new ArrayList<>();
        for (Changeset c : s.changesets) {
            if (max > 0 && out.size() >= max) break;
            if (wanted.test(c)) out.add(commit(s, c));
        }
        return out;
    }

    /** The changesets inside the branches, ranges and revisions asked for, or null when there is no such filter. */
    private Set<Integer> inside(VirtualFile root, Snapshot s, VcsLogFilterCollection filters) {
        VcsLogBranchFilter branches = filters.get(VcsLogFilterCollection.BRANCH_FILTER);
        VcsLogRevisionFilter revisions = filters.get(VcsLogFilterCollection.REVISION_FILTER);
        VcsLogRangeFilter ranges = filters.get(VcsLogFilterCollection.RANGE_FILTER);
        if (branches == null && revisions == null && ranges == null) return null;
        Set<Integer> heads = new HashSet<>();
        if (branches != null) for (VcsRef r : refs(root, s)) if (r.getType().isBranch() && branches.matches(r.getName())) heads.add(Changeset.idOf(r.getCommitHash().asString()));
        if (revisions != null) for (CommitId c : revisions.getHeads()) if (c.getRoot().equals(root)) heads.add(Changeset.idOf(c.getHash().asString()));
        Set<Integer> inside = s.reachable(heads);
        if (ranges != null) for (VcsLogRangeFilter.RefRange r : ranges.getRanges()) {
            Set<Integer> in = s.reachable(resolve(root, s, r.getInclusiveRef()));
            in.removeAll(s.reachable(resolve(root, s, r.getExclusiveRef())));
            inside.addAll(in);
        }
        return inside;
    }

    /** The changesets that touched the paths, or null when the whole workspace was asked for. */
    private Set<Integer> touching(VirtualFile root, Snapshot s, VcsLogStructureFilter filter) throws VcsException {
        Set<Integer> ids = new HashSet<>();
        try {
            Repository r = repositories.root(root).repository();
            for (FilePath f : filter.getFiles()) {
                if (f.getPath().equals(root.getPath())) return null;
                if (!f.getPath().startsWith(root.getPath() + "/")) continue;
                ids.addAll(r.touching(s, f.getPath().substring(root.getPath().length()), f.isDirectory(), loaded(root, s), LogRepositories.CHECK));
            }
            return ids;
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
    }

    private List<Integer> resolve(VirtualFile root, Snapshot s, String reference) {
        Hash h = resolveReference(reference, root);
        return h == null ? List.of() : List.of(Changeset.idOf(h.asString()));
    }

    /** A changeset number, "cs:1873", a branch or a label. */
    @Override
    public Hash resolveReference(String reference, VirtualFile root) {
        try {
            Snapshot s = repositories.root(root).snapshot();
            Changeset c = s.get(Changeset.parse(reference));
            if (c != null) return hash(c);
            for (VcsRef r : refs(root, s)) if (r.getName().equals(reference.strip())) return r.getCommitHash();
        } catch (VcsException e) {
            // Nothing is known, so nothing resolves; loading the Log itself reports the reason.
        }
        return null;
    }

    @Override
    public VcsUser getCurrentUser(VirtualFile root) throws VcsException {
        try {
            String name = repositories.root(root).user();
            return name.isEmpty() ? null : user(name);
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
    }

    @Override
    public Collection<String> getContainingBranches(VirtualFile root, Hash commit) throws VcsException {
        return repositories.root(root).snapshot().containingBranches(Changeset.idOf(commit.asString()));
    }

    @Override
    public String getCurrentBranch(VirtualFile root) {
        try {
            return repositories.root(root).workspace().branch();
        } catch (CmException e) {
            return null;
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getPropertyValue(VcsLogProperties.VcsLogProperty<T> property) {
        // Indexing would ask for the files of every changeset, one command each.
        if (property == VcsLogProperties.SUPPORTS_INDEXING || property == VcsLogProperties.HAS_COMMITTER) return (T) Boolean.FALSE;
        if (property == VcsLogProperties.SUPPORTS_LOG_DIRECTORY_HISTORY || property == VcsLogProperties.LIGHTWEIGHT_BRANCHES || property == VcsLogProperties.SUPPORTS_PARENTS_FILTER) return (T) Boolean.TRUE;
        return null;
    }

    /** {@code hash}: the changeset {@code path} belongs to, or null for the loaded one. */
    void fileHistory(VirtualFile root, FilePath path, Hash hash, VcsLogFilterCollection filters, Consumer<? super VcsFileRevision> consumer) throws VcsException {
        Snapshot s = hash == null ? repositories.root(root).snapshot(SAME_MOMENT_MILLIS) : containing(root, List.of(hash.asString()));
        int at = hash == null ? loaded(root, s) : Changeset.idOf(hash.asString());
        Set<Integer> asked = inside(root, s, filters);
        Set<Integer> inside = asked != null ? asked : s.reachable(List.of(at));
        try {
            Repository r = repositories.root(root).repository();
            r.fileHistory(s, path.getPath().substring(root.getPath().length()), at, inside, LogRepositories.CHECK, f -> {
                Changeset c = f.changeset();
                PlasticRevision revision = PlasticRevision.at(r, root, PlasticRevision.path(root, f.path(), false), c);
                consumer.consume(new PlasticFileRevision(revision, user(c.owner()), c.time(), s.message(c), c.branch(), f.deleted()));
            });
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
    }

    VirtualFile root(FilePath path) throws VcsException {
        VirtualFile root = VcsUtil.getVcsRootFor(project, path);
        if (root == null) throw new VcsException(path + " is not in a workspace of this project");
        return root;
    }

    @Override
    public VcsLogDiffHandler getDiffHandler() {
        return diffs;
    }

    @Override
    public VcsLogRefManager getReferenceManager() {
        return refs;
    }

    /** Check-ins, updates and switches rewrite the workspace's tree file, whichever program did them. */
    @Override
    public Disposable subscribeToRootRefreshEvents(Collection<? extends VirtualFile> roots, VcsLogRefresher refresher) {
        List<ScheduledFuture<?>> watches = new ArrayList<>();
        for (VirtualFile root : roots) {
            LogRepositories.Root r = repositories.root(root);
            Object[] seen = {r.stamp(), null};
            watches.add(AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay(() -> {
                Object now = r.stamp();
                // Wait until the file has been quiet for one round: an update writes it more than once.
                if (!now.equals(seen[0]) && now.equals(seen[1])) {
                    seen[0] = now;
                    refresher.refresh(root);
                }
                seen[1] = now;
            }, 2, 2, TimeUnit.SECONDS));
        }
        return () -> watches.forEach(w -> w.cancel(false));
    }

    private Set<VcsRef> refs(VirtualFile root, Snapshot s) {
        Set<VcsRef> out = new HashSet<>();
        s.branches.forEach((name, id) -> out.add(new VcsRefImpl(hash(s.get(id)), name, PlasticRefs.BRANCH, root)));
        s.labels.forEach((name, id) -> out.add(new VcsRefImpl(hash(s.get(id)), name, PlasticRefs.LABEL, root)));
        Changeset loaded = s.get(loaded(root, s));
        if (loaded != null) out.add(new VcsRefImpl(hash(loaded), "HEAD", PlasticRefs.HEAD, root));
        return out;
    }

    /** The changeset the workspace has loaded; the head of its branch when the workspace does not tell. */
    int loaded(VirtualFile root, Snapshot s) {
        try {
            Workspace w = repositories.root(root).workspace();
            if (s.get(w.changeset()) != null) return w.changeset();
            if (w.branch() != null && s.branches.containsKey(w.branch())) return s.branches.get(w.branch());
        } catch (CmException e) {
            // Falls through to the newest changeset.
        }
        return s.changesets.isEmpty() ? -1 : s.changesets.getFirst().id();
    }

    private static TimedVcsCommit commit(Snapshot s, Changeset c) {
        return new TimedVcsCommitImpl(hash(c), parents(s, c), c.time());
    }

    private static VcsCommitMetadata metadata(VirtualFile root, Snapshot s, Changeset c) {
        VcsUser u = user(c.owner());
        return new VcsCommitMetadataImpl(hash(c), parents(s, c), c.time(), root, subject(s, c), u, s.message(c), u, c.time());
    }

    private static String subject(Snapshot s, Changeset c) {
        return s.message(c).lines().findFirst().orElse("");
    }

    private static List<Hash> parents(Snapshot s, Changeset c) {
        return s.parents(c.id()).stream().map(id -> hash(s.get(id))).toList();
    }

    private static Hash hash(Changeset c) {
        return HashImpl.build(c.hash());
    }

    /** Plastic knows people by their e-mail address; the Log shows the part before the @. */
    @SuppressWarnings("deprecation")
    private static VcsUser user(String owner) {
        int at = owner.indexOf('@');
        return new VcsUserImpl(at > 0 ? owner.substring(0, at) : owner, at > 0 ? owner : "");
    }
}
