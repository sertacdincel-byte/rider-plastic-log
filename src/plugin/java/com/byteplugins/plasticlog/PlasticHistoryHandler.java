package com.byteplugins.plasticlog;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.VcsKey;
import com.intellij.openapi.vcs.history.VcsFileRevision;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.vcs.log.Hash;
import com.intellij.vcs.log.VcsLogFileHistoryHandler;
import com.intellij.vcs.log.VcsLogFilterCollection;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;

/** Fills Rider's own file history tab. */
public final class PlasticHistoryHandler implements VcsLogFileHistoryHandler {
    private final PlasticLogProvider provider;

    public PlasticHistoryHandler(Project project) {
        provider = new PlasticLogProvider(project);
    }

    @Override
    public VcsKey getSupportedVcs() {
        return provider.getSupportedVcs();
    }

    @Override
    public boolean isFastStartSupported() {
        return false;
    }

    @Override
    public void getHistoryFast(VirtualFile root, FilePath path, Hash hash, VcsLogFilterCollection filters, int count, Function1<? super VcsFileRevision, Unit> consumer) throws VcsException {
        collectHistory(root, path, hash, filters, consumer);
    }

    @Override
    public void collectHistory(VirtualFile root, FilePath path, Hash hash, VcsLogFilterCollection filters, Function1<? super VcsFileRevision, Unit> consumer) throws VcsException {
        provider.fileHistory(root, path, hash, filters, consumer::invoke);
    }

    /** Only the index asks for renames, and there is none; the revisions carry their paths. */
    @Override
    public Rename getRename(VirtualFile root, FilePath path, Hash before, Hash after) {
        return null;
    }
}
