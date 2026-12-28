package com.byteplugins.plasticlog;

import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.RepositoryLocation;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.history.VcsFileRevisionEx;
import com.intellij.openapi.vcs.history.VcsRevisionNumber;
import com.intellij.vcs.log.VcsUser;

import java.util.Date;

/** One row of a file's history. */
final class PlasticFileRevision extends VcsFileRevisionEx {
    private final PlasticRevision revision;
    private final VcsUser user;
    private final long time;
    private final String message;
    private final String branch;
    private final boolean deleted;

    PlasticFileRevision(PlasticRevision revision, VcsUser user, long time, String message, String branch, boolean deleted) {
        this.revision = revision;
        this.user = user;
        this.time = time;
        this.message = message;
        this.branch = branch;
        this.deleted = deleted;
    }

    @Override
    public FilePath getPath() {
        return revision.getFile();
    }

    @Override
    public boolean isDeleted() {
        return deleted;
    }

    @Override
    public VcsRevisionNumber getRevisionNumber() {
        return revision.getRevisionNumber();
    }

    @Override
    public String getAuthor() {
        return user.getName();
    }

    @Override
    public String getAuthorEmail() {
        return user.getEmail();
    }

    @Override
    public String getCommitterName() {
        return user.getName();
    }

    @Override
    public String getCommitterEmail() {
        return user.getEmail();
    }

    @Override
    public Date getAuthorDate() {
        return new Date(time);
    }

    @Override
    public Date getRevisionDate() {
        return new Date(time);
    }

    @Override
    public String getCommitMessage() {
        return message;
    }

    @Override
    public String getBranchName() {
        return branch;
    }

    @Override
    public RepositoryLocation getChangedRepositoryPath() {
        return null;
    }

    @Override
    public byte[] loadContent() throws VcsException {
        return deleted ? new byte[0] : revision.getContentAsBytes();
    }

    @Override
    @SuppressWarnings("deprecation")
    public byte[] getContent() throws VcsException {
        return loadContent();
    }
}
