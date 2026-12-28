package com.byteplugins.plasticlog;

import com.byteplugins.plasticlog.core.Branches;
import com.byteplugins.plasticlog.core.Changeset;
import com.byteplugins.plasticlog.core.CmException;
import com.byteplugins.plasticlog.core.Merges;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.FileStatus;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangeListManagerGate;
import com.intellij.openapi.vcs.changes.ChangeProvider;
import com.intellij.openapi.vcs.changes.ChangelistBuilder;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.changes.CurrentContentRevision;
import com.intellij.openapi.vcs.changes.VcsDirtyScope;
import com.intellij.openapi.vfs.VirtualFile;
import com.unity.versioncontrol.application.PlasticVcs;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The official local changes, except while a merge has conflicts: the official plugin cannot read what cm says then and shows no change at all. */
final class ConflictChanges implements ChangeProvider {
    private final Project project;
    private final ChangeProvider official;

    ConflictChanges(Project project, ChangeProvider official) {
        this.project = project;
        this.official = official;
    }

    @Override
    public void getChanges(VcsDirtyScope scope, ChangelistBuilder builder, ProgressIndicator progress, ChangeListManagerGate gate) throws VcsException {
        List<VirtualFile> roots = BranchOperations.of(project).roots();
        if (roots.stream().noneMatch(r -> MergeOperations.conflicts(r) != null)) {
            official.getChanges(scope, builder, progress, gate);
            return;
        }
        for (VirtualFile root : roots) read(root, builder);
    }

    private static final class Sides {
        FilePath before, after;
        boolean conflict;
    }

    private void read(VirtualFile root, ChangelistBuilder builder) throws VcsException {
        LogRepositories.Root r = project.getService(LogRepositories.class).root(root);
        Merges.Running running = MergeOperations.conflicts(root);
        try {
            Changeset loaded = r.snapshot().get(r.workspace().changeset());
            if (loaded == null) throw new VcsException("Cannot tell which changeset is loaded in " + root.getPath());
            Map<String, Sides> all = new LinkedHashMap<>();
            for (Branches.Pending p : Branches.pending(LogRepositories.Root.cm(), r.path())) {
                FilePath path = PlasticRevision.path(root, p.path(), p.directory());
                if (p.kind().equals("PR")) {
                    builder.processUnversionedFile(path);
                    continue;
                }
                boolean added = p.kind().contains("AD") || p.kind().contains("CP"), deleted = p.kind().contains("DE") || p.kind().contains("LD");
                if (p.directory() && !added && !deleted && p.oldPath() == null) continue;
                // A file that takes the place of another one is pending twice, as deleted and as added.
                Sides s = all.computeIfAbsent(p.path().toLowerCase(Locale.ROOT), k -> new Sides());
                if (!added) s.before = p.oldPath() == null ? path : PlasticRevision.path(root, p.oldPath(), p.directory());
                if (!deleted) s.after = path;
                s.conflict |= running != null && (running.open().contains(p.path()) || running.binary().contains(p.path()));
            }
            for (Sides s : all.values()) {
                ContentRevision before = s.before == null ? null : PlasticRevision.at(r.repository(), root, s.before, loaded), after = s.after == null ? null : CurrentContentRevision.create(s.after);
                FileStatus status = s.conflict ? FileStatus.MERGED_WITH_CONFLICTS : before == null ? FileStatus.ADDED : after == null ? FileStatus.DELETED : FileStatus.MODIFIED;
                builder.processChange(new Change(before, after, status), PlasticVcs.getKey());
            }
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
    }

    @Override
    public boolean isModifiedDocumentTrackingRequired() {
        return official.isModifiedDocumentTrackingRequired();
    }

    @Override
    public void doCleanup(List<VirtualFile> files) {
        official.doCleanup(files);
    }
}
