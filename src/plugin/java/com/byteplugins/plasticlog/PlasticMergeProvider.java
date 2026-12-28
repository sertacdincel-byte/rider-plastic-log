package com.byteplugins.plasticlog;

import com.byteplugins.plasticlog.core.CmException;
import com.byteplugins.plasticlog.core.Merges;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.history.VcsRevisionNumber;
import com.intellij.openapi.vcs.merge.MergeData;
import com.intellij.openapi.vcs.merge.MergeDialogCustomizer;
import com.intellij.openapi.vcs.merge.MergeProvider;
import com.intellij.openapi.vfs.VirtualFile;

import java.util.Collection;

/** The three versions of a file in conflict, for Rider's own merge windows. */
public final class PlasticMergeProvider implements MergeProvider {
    private final Project project;
    private final boolean atOnce;

    /** {@code atOnce}: tell Plastic about every resolved file itself, for windows that Rider opens. */
    PlasticMergeProvider(Project project, boolean atOnce) {
        this.project = project;
        this.atOnce = atOnce;
    }

    private VirtualFile root(VirtualFile file) {
        return BranchOperations.of(project).roots().stream().filter(r -> file.getPath().startsWith(r.getPath() + "/")).findFirst().orElse(null);
    }

    private Merges.Running running(VirtualFile file) {
        VirtualFile root = root(file);
        return root == null ? null : MergeOperations.noted(root);
    }

    private Merges.Conflict conflict(VirtualFile file) {
        Merges.Running running = running(file);
        if (running == null) return null;
        String path = MergeOperations.server(root(file), file.getPath(), running);
        return running.conflicts().stream().filter(c -> c.path().equals(path)).findFirst().orElse(null);
    }

    @Override
    public MergeData loadRevisions(VirtualFile file) throws VcsException {
        Merges.Conflict c = conflict(file);
        if (c == null) throw new VcsException(file.getName() + " is not in conflict");
        MergeData d = new MergeData();
        d.ORIGINAL = content(file, c, c.base());
        d.LAST = content(file, c, c.source());
        d.CURRENT = content(file, c, c.destination());
        d.LAST_REVISION_NUMBER = number(c.source());
        d.CURRENT_REVISION_NUMBER = number(c.destination());
        d.ORIGINAL_REVISION_NUMBER = number(c.base());
        return d;
    }

    private byte[] content(VirtualFile file, Merges.Conflict c, int changeset) throws VcsException {
        String spec = c.spec(changeset);
        if (spec == null) return new byte[0];
        try {
            return project.getService(LogRepositories.class).root(root(file)).repository().content(spec, LogRepositories.CHECK);
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
    }

    private static VcsRevisionNumber number(int changeset) {
        return changeset >= 0 ? new VcsRevisionNumber.Int(changeset) : VcsRevisionNumber.NULL;
    }

    @Override
    public void conflictResolvedForFile(VirtualFile file) {
        if (atOnce) MergeOperations.of(project).resolved(root(file), file);
    }

    @Override
    public boolean isBinary(VirtualFile file) {
        Merges.Running running = running(file);
        return running != null && running.binary().contains(MergeOperations.server(root(file), file.getPath(), running));
    }

    @Override
    public MergeDialogCustomizer createDefaultMergeDialogCustomizer() {
        return new MergeDialogCustomizer() {
            @Override
            public String getMultipleFileMergeDescription(Collection<? extends VirtualFile> files) {
                Merges.Running running = files.isEmpty() ? null : running(files.iterator().next());
                return running == null ? "" : BranchOperations.escape(running.title());
            }

            @Override
            public String getLeftPanelTitle(VirtualFile file) {
                Merges.Conflict c = conflict(file);
                return c == null ? "Mine" : "Mine, cs:" + c.destination();
            }

            @Override
            public String getRightPanelTitle(VirtualFile file, VcsRevisionNumber revision) {
                Merges.Conflict c = conflict(file);
                return c == null ? "Theirs" : "Theirs, " + (c.source() < 0 ? "shelve " + -c.source() : "cs:" + c.source());
            }
        };
    }
}
