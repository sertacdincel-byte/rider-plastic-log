package com.byteplugins.plasticlog;

import com.byteplugins.plasticlog.core.Checkin;
import com.byteplugins.plasticlog.core.Cm;
import com.byteplugins.plasticlog.core.CmException;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.CheckinProjectPanel;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangeList;
import com.intellij.openapi.vcs.changes.ChangeListManager;
import com.intellij.openapi.vcs.changes.CommitContext;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.checkin.CheckinEnvironment;
import com.intellij.openapi.vcs.ui.RefreshableOnComponent;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.PairConsumer;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The official check-in with two parts replaced for the Commit tab. The official one adds new files only after it has returned,
 * so a check-in that follows at once misses them, and it cannot check in files deleted or moved outside the IDE.
 */
final class PlasticCheckin implements CheckinEnvironment {
    private final Project project;
    private final CheckinEnvironment official;

    PlasticCheckin(Project project, CheckinEnvironment official) {
        this.project = project;
        this.official = official;
    }

    @Override
    public List<VcsException> commit(List<? extends Change> changes, String message) {
        return commit(changes, message, new CommitContext(), new HashSet<>());
    }

    @Override
    public List<VcsException> commit(List<? extends Change> changes, String message, CommitContext context, Set<? super String> feedback) {
        List<Checkin.Item> chosen = new ArrayList<>();
        for (Change c : changes) chosen.add(new Checkin.Item(path(c).getPath(), path(c).isDirectory()));
        if (chosen.isEmpty()) return List.of();
        Collection<Change> pending = new HashSet<>(ChangeListManager.getInstance(project).getAllChanges());
        changes.forEach(pending::remove);
        try {
            MergeOperations.of(project).refuseConflicts(chosen.stream().map(Checkin.Item::path).toList());
            Checkin.Result r = Checkin.run(cm(), chosen, pending.stream().map(c -> path(c).getPath()).toList(), message);
            MergeOperations.of(project).checkedIn(BranchOperations.of(project).roots());
            if (r.changeset() >= 0) feedback.add("cs:" + r.changeset());
            if (!r.extra().isEmpty()) feedback.add("Checked in without being selected: " + String.join(", ", r.extra()));
            return List.of();
        } catch (VcsException e) {
            return List.of(e);
        } catch (CmException e) {
            return List.of(new VcsException(e.getMessage(), e));
        }
    }

    static FilePath path(Change c) {
        ContentRevision r = c.getAfterRevision() != null ? c.getAfterRevision() : c.getBeforeRevision();
        return r.getFile();
    }

    @Override
    public List<VcsException> scheduleUnversionedFilesForAddition(List<? extends VirtualFile> files) {
        try {
            Checkin.add(cm(), files.stream().map(VirtualFile::getPath).toList());
            return List.of();
        } catch (CmException e) {
            return List.of(new VcsException(e.getMessage(), e));
        }
    }

    private static Cm cm() {
        return new Cm(Cm.locate(), Path.of(PathManager.getSystemPath()));
    }

    @Override
    public List<VcsException> scheduleMissingFileForDeletion(List<? extends FilePath> files) {
        return official.scheduleMissingFileForDeletion(files);
    }

    @Override
    @SuppressWarnings("deprecation")
    public RefreshableOnComponent createAdditionalOptionsPanel(CheckinProjectPanel panel, PairConsumer<Object, Object> additionalDataConsumer) {
        return official.createAdditionalOptionsPanel(panel, additionalDataConsumer);
    }

    @Override
    public RefreshableOnComponent createCommitOptions(CheckinProjectPanel commitPanel, CommitContext commitContext) {
        return official.createCommitOptions(commitPanel, commitContext);
    }

    @Override
    public String getDefaultMessageFor(FilePath[] files) {
        return official.getDefaultMessageFor(files);
    }

    @Override
    public String getHelpId() {
        return official.getHelpId();
    }

    @Override
    public String getCheckinOperationName() {
        return official.getCheckinOperationName();
    }

    @Override
    public boolean keepChangeListAfterCommit(ChangeList list) {
        return official.keepChangeListAfterCommit(list);
    }

    @Override
    public boolean isRefreshAfterCommitNeeded() {
        return official.isRefreshAfterCommitNeeded();
    }
}
