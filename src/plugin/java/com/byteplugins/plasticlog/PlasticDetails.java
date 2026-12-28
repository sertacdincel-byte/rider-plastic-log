package com.byteplugins.plasticlog;

import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.vcs.log.Hash;
import com.intellij.vcs.log.VcsFullCommitDetails;
import com.intellij.vcs.log.VcsUser;
import com.intellij.vcs.log.impl.VcsCommitMetadataImpl;

import java.util.Collection;
import java.util.List;

final class PlasticDetails extends VcsCommitMetadataImpl implements VcsFullCommitDetails {
    private final List<Change> changes;

    PlasticDetails(Hash hash, List<Hash> parents, long time, VirtualFile root, String subject, VcsUser user, String message, List<Change> changes) {
        super(hash, parents, time, root, subject, user, message, user, time);
        this.changes = changes;
    }

    @Override
    public Collection<Change> getChanges() {
        return changes;
    }

    /** cm compares a merge with the branch it went into, which is the first parent. */
    @Override
    public Collection<Change> getChanges(int parent) {
        return parent == 0 ? changes : List.of();
    }
}
