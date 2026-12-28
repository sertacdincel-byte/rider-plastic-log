package com.byteplugins.plasticlog;

import com.byteplugins.plasticlog.core.Changeset;
import com.byteplugins.plasticlog.core.Merges;
import com.intellij.dvcs.cherrypick.VcsCherryPicker;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vcs.VcsKey;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.vcs.log.VcsCommitMetadata;
import com.unity.versioncontrol.application.PlasticVcs;

import java.util.Collection;
import java.util.List;

/** Puts Rider's own Cherry-Pick button and menu item to work. */
public final class PlasticCherryPicker extends VcsCherryPicker {
    private final Project project;

    public PlasticCherryPicker(Project project) {
        this.project = project;
    }

    @Override
    public VcsKey getSupportedVcs() {
        return PlasticVcs.getKey();
    }

    @Override
    public String getActionTitle() {
        return "Cherry-Pick";
    }

    /** Each one has to be checked in before the next, or the history could not tell them apart. */
    @Override
    public boolean cherryPick(List<? extends VcsCommitMetadata> commits) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (commits.size() != 1) {
                Messages.showInfoMessage(project, "Select one changeset, commit it, then take the next.", "Cherry-Pick");
                return;
            }
            VcsCommitMetadata c = commits.getFirst();
            MergeOperations.of(project).mergeCommit(c.getRoot(), Merges.Kind.CHERRY_PICK, Changeset.idOf(c.getId().asString()));
        }, project.getDisposed());
        return true;
    }

    @Override
    public boolean canHandleForRoots(Collection<? extends VirtualFile> roots) {
        return BranchOperations.of(project).roots().containsAll(roots);
    }
}
