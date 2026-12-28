package com.byteplugins.plasticlog;

import com.byteplugins.plasticlog.core.Changeset;
import com.byteplugins.plasticlog.core.CmException;
import com.byteplugins.plasticlog.core.FileChange;
import com.byteplugins.plasticlog.core.Repository;
import com.byteplugins.plasticlog.core.Snapshot;
import com.intellij.diff.DiffContentFactory;
import com.intellij.diff.DiffDialogHints;
import com.intellij.diff.DiffManager;
import com.intellij.diff.chains.DiffRequestChain;
import com.intellij.diff.chains.SimpleDiffRequestChain;
import com.intellij.diff.contents.DiffContent;
import com.intellij.diff.requests.DiffRequest;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangeListManager;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.changes.CurrentContentRevision;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.vcs.CompareWithLocalDialog;
import com.intellij.vcs.log.Hash;
import com.intellij.vcs.log.VcsLogDiffHandler;
import com.intellij.vcsUtil.VcsUtil;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Compares two changesets, or a changeset with the files on disk, for the Log and the file history. */
final class PlasticDiffHandler implements VcsLogDiffHandler {
    private static final String LOCAL = "Local";

    private final Project project;
    private final LogRepositories repositories;
    private final PlasticLogProvider provider;

    PlasticDiffHandler(Project project, LogRepositories repositories, PlasticLogProvider provider) {
        this.project = project;
        this.repositories = repositories;
        this.provider = provider;
    }

    @Override
    public void showDiff(VirtualFile root, FilePath left, Hash leftHash, FilePath right, Hash rightHash) {
        FilePath any = left != null ? left : right;
        if (any == null) return;
        if (any.isDirectory()) {
            showDiffForPaths(root, List.of(any), leftHash, rightHash);
            return;
        }
        show(any, () -> new SimpleDiffRequest(any.getName(), content(root, left, leftHash), content(root, right, rightHash), title(leftHash), title(rightHash)));
    }

    @Override
    public void showDiffWithLocal(VirtualFile root, FilePath path, Hash hash, FilePath local) {
        if (local.isDirectory()) {
            showDiffForPaths(root, List.of(local), hash, null);
            return;
        }
        show(local, () -> {
            VirtualFile file = local.getVirtualFile();
            DiffContent now = file == null ? DiffContentFactory.getInstance().createEmpty() : DiffContentFactory.getInstance().create(project, file);
            return new SimpleDiffRequest(local.getName(), content(root, path, hash), now, title(hash), LOCAL);
        });
    }

    /** {@code right}: null for the files on disk. */
    @Override
    public void showDiffForPaths(VirtualFile root, Collection<FilePath> paths, Hash left, Hash right) {
        Collection<FilePath> wanted = paths == null || paths.isEmpty() ? List.of(VcsUtil.getFilePath(root)) : List.copyOf(paths);
        String title = "Changes Between " + title(left) + " and " + (right == null ? LOCAL : title(right));
        ApplicationManager.getApplication().invokeLater(() -> CompareWithLocalDialog.showChanges(project, title,
                right == null ? CompareWithLocalDialog.LocalContent.AFTER : CompareWithLocalDialog.LocalContent.NONE, () -> changes(root, wanted, left, right)));
    }

    Collection<Change> changes(VirtualFile root, Collection<FilePath> paths, Hash left, Hash right) throws VcsException {
        LogRepositories.Root r = repositories.root(root);
        Snapshot s = provider.containing(root, right == null ? List.of(left.asString()) : List.of(left.asString(), right.asString()));
        Changeset from = s.get(Changeset.idOf(left.asString()));
        Changeset to = s.get(right == null ? provider.loaded(root, s) : Changeset.idOf(right.asString()));
        try {
            Repository repository = r.repository();
            List<Change> between = new ArrayList<>();
            for (FileChange f : repository.between(from.id(), to.id(), LogRepositories.CHECK)) between.add(PlasticRevision.change(repository, root, from, to, f));
            Collection<Change> all = right == null ? withLocal(between, repository, root, from) : between;
            return all.stream().filter(c -> under(c.getBeforeRevision(), paths) || under(c.getAfterRevision(), paths)).toList();
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
    }

    /** Puts the pending changes on top of what changed up to the loaded changeset. */
    private Collection<Change> withLocal(List<Change> between, Repository repository, VirtualFile root, Changeset from) {
        // By the path a file has in the loaded changeset; without one it is gone there.
        Map<FilePath, ContentRevision> before = new LinkedHashMap<>();
        List<Change> out = new ArrayList<>();
        for (Change c : between) {
            if (c.getAfterRevision() == null) out.add(c);
            else before.put(c.getAfterRevision().getFile(), c.getBeforeRevision());
        }
        for (Change c : ChangeListManager.getInstance(project).getAllChanges()) {
            FilePath old = c.getBeforeRevision() == null ? null : c.getBeforeRevision().getFile(), now = c.getAfterRevision() == null ? null : c.getAfterRevision().getFile();
            if (!under(root, old) && !under(root, now)) continue;
            ContentRevision was = old == null ? null : before.containsKey(old) ? before.remove(old) : PlasticRevision.at(repository, root, old, from);
            ContentRevision is = now == null ? null : CurrentContentRevision.create(now);
            if (was != null || is != null) out.add(new Change(was, is));
        }
        before.forEach((path, was) -> out.add(new Change(was, CurrentContentRevision.create(path))));
        return out;
    }

    private static boolean under(VirtualFile root, FilePath path) {
        return path != null && path.getPath().startsWith(root.getPath() + "/");
    }

    private static boolean under(ContentRevision r, Collection<FilePath> paths) {
        return r != null && paths.stream().anyMatch(p -> r.getFile().isUnder(p, false));
    }

    @Override
    public ContentRevision createContentRevision(FilePath path, Hash hash) {
        try {
            VirtualFile root = provider.root(path);
            Changeset c = provider.containing(root, List.of(hash.asString())).get(Changeset.idOf(hash.asString()));
            return PlasticRevision.at(repositories.root(root).repository(), root, path, c);
        } catch (VcsException | CmException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    private DiffContent content(VirtualFile root, FilePath path, Hash hash) throws VcsException {
        if (path == null || hash == null) return DiffContentFactory.getInstance().createEmpty();
        Changeset c = provider.containing(root, List.of(hash.asString())).get(Changeset.idOf(hash.asString()));
        try {
            byte[] bytes = PlasticRevision.at(repositories.root(root).repository(), root, path, c).getContentAsBytes();
            return DiffContentFactory.getInstance().createFromBytes(project, bytes, path);
        } catch (CmException | IOException e) {
            throw new VcsException(e.getMessage(), e);
        }
    }

    private void show(FilePath path, ThrowableComputable<DiffRequest, VcsException> request) {
        DiffRequestChain chain = SimpleDiffRequestChain.fromProducer(com.intellij.diff.chains.SimpleDiffRequestProducer.create(path, request::compute));
        ApplicationManager.getApplication().invokeLater(() -> DiffManager.getInstance().showDiff(project, chain, DiffDialogHints.DEFAULT));
    }

    private static String title(Hash hash) {
        return hash == null ? "" : "cs:" + Changeset.idOf(hash.asString());
    }
}
