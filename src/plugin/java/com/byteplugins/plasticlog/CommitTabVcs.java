package com.byteplugins.plasticlog;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.options.advanced.AdvancedSettings;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.changes.ChangeProvider;
import com.intellij.openapi.vcs.checkin.CheckinEnvironment;
import com.intellij.openapi.vcs.merge.MergeProvider;
import com.intellij.openapi.vcs.update.UpdateEnvironment;
import com.intellij.vcs.commit.CommitMode;
import com.unity.versioncontrol.application.PlasticVcs;

/** The official version control with Rider's Commit tab, which Rider itself only offers to distributed ones such as Git. */
public final class CommitTabVcs extends PlasticVcs {
    public CommitTabVcs(Project project) {
        super(project);
        Logger.getInstance(CommitTabVcs.class).info("Commit tab available in " + project.getName());
    }

    @Override
    public CommitMode getForcedCommitMode(CommitMode mode) {
        return mode instanceof CommitMode.NonModalCommitMode ? null : new CommitMode.NonModalCommitMode(AdvancedSettings.getBoolean("vcs.commit.tool.window"), false);
    }

    @Override
    public ChangeProvider getChangeProvider() {
        ChangeProvider official = super.getChangeProvider();
        return official == null ? null : new ConflictChanges(getProject(), official);
    }

    @Override
    public UpdateEnvironment getUpdateEnvironment() {
        return new UpdateOperations.Environment(getProject());
    }

    /** For "Resolve" beside the conflicts in the Commit tab. */
    @Override
    public MergeProvider getMergeProvider() {
        return new PlasticMergeProvider(getProject(), true);
    }

    @Override
    public CheckinEnvironment getCheckinEnvironment() {
        CheckinEnvironment official = super.getCheckinEnvironment();
        return official == null ? null : new PlasticCheckin(getProject(), official);
    }
}
