package com.byteplugins.plasticlog;

import com.byteplugins.plasticlog.core.Changeset;
import com.byteplugins.plasticlog.core.CmException;
import com.byteplugins.plasticlog.core.FileChange;
import com.byteplugins.plasticlog.core.Repository;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.changes.ByteBackedContentRevision;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.history.ShortVcsRevisionNumber;
import com.intellij.openapi.vcs.history.VcsRevisionNumber;
import com.intellij.openapi.vfs.CharsetToolkit;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.vcsUtil.VcsUtil;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** One side of a changed file; its content is fetched when a diff asks for it. */
final class PlasticRevision implements ByteBackedContentRevision {
    /** {@code asString} is what the platform makes the hash of a commit from. */
    record Number(int changeset, String asString) implements ShortVcsRevisionNumber {
        @Override
        public String toShortString() {
            return "cs:" + changeset;
        }

        @Override
        public String toString() {
            return toShortString();
        }

        @Override
        public int compareTo(VcsRevisionNumber o) {
            return o instanceof Number n ? Integer.compare(changeset, n.changeset) : 0;
        }
    }

    private final Repository repository;
    private final FilePath path;
    private final Number number;
    private final String spec;

    private PlasticRevision(Repository repository, FilePath path, Changeset changeset, String spec) {
        this.repository = repository;
        this.path = path;
        this.number = new Number(changeset.id(), changeset.hash());
        this.spec = spec;
    }

    static List<Change> changes(Repository repository, VirtualFile root, Changeset parent, Changeset changeset, List<FileChange> files) {
        List<Change> out = new ArrayList<>(files.size());
        for (FileChange f : files) out.add(change(repository, root, parent, changeset, f));
        return out;
    }

    static Change change(Repository repository, VirtualFile root, Changeset from, Changeset to, FileChange f) {
        ContentRevision before = f.oldPath() == null ? null : new PlasticRevision(repository, path(root, f.oldPath(), f.directory()), from, f.oldSpec());
        ContentRevision after = f.newPath() == null ? null : new PlasticRevision(repository, path(root, f.newPath(), f.directory()), to, f.newSpec());
        return new Change(before, after);
    }

    /** A file as it was in a changeset, under the name it had there. */
    static PlasticRevision at(Repository repository, VirtualFile root, FilePath path, Changeset changeset) {
        return new PlasticRevision(repository, path, changeset, Repository.content(path.getPath().substring(root.getPath().length()), changeset.id()));
    }

    static FilePath path(VirtualFile root, String serverPath, boolean directory) {
        return VcsUtil.getFilePath(root.getPath() + serverPath, directory);
    }

    @Override
    public byte[] getContentAsBytes() throws VcsException {
        if (path.isDirectory()) return null;
        // An Xlink points into another repository and has no content of its own.
        if (spec == null) return "(Xlink)".getBytes(StandardCharsets.UTF_8);
        try {
            return repository.content(spec, LogRepositories.CHECK);
        } catch (CmException e) {
            throw new VcsException(e.getMessage(), e);
        }
    }

    @Override
    public String getContent() throws VcsException {
        byte[] b = getContentAsBytes();
        return b == null ? null : CharsetToolkit.bytesToString(b, path.getCharset());
    }

    @Override
    public FilePath getFile() {
        return path;
    }

    @Override
    public VcsRevisionNumber getRevisionNumber() {
        return number;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof PlasticRevision r && path.equals(r.path) && number.equals(r.number) && Objects.equals(spec, r.spec);
    }

    @Override
    public int hashCode() {
        return Objects.hash(path, number, spec);
    }
}
