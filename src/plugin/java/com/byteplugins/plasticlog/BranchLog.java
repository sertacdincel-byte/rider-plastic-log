package com.byteplugins.plasticlog;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.vcs.log.VcsLogFilterCollection;
import com.intellij.vcs.log.VcsLogProvider;
import com.intellij.vcs.log.data.VcsLogData;
import com.intellij.vcs.log.impl.CustomVcsLogUiFactoryProvider;
import com.intellij.vcs.log.impl.MainVcsLogUiProperties;
import com.intellij.vcs.log.impl.VcsLogManager;
import com.intellij.vcs.log.ui.VcsLogColorManager;
import com.intellij.vcs.log.ui.VcsLogUiImpl;
import com.intellij.vcs.log.visible.VisiblePackRefresherImpl;

import java.util.Map;
import javax.swing.JComponent;

/** Gives the Log of a Plastic project the branch tree that Git projects have. */
public final class BranchLog implements CustomVcsLogUiFactoryProvider {
    public BranchLog(Project project) {}

    /** A project that also has Git roots keeps Git's own tree. */
    @Override
    public boolean isActive(Map<VirtualFile, VcsLogProvider> providers) {
        return !providers.isEmpty() && providers.values().stream().allMatch(p -> p instanceof PlasticLogProvider);
    }

    @Override
    public VcsLogManager.VcsLogUiFactory<Ui> createLogUiFactory(String id, VcsLogManager manager, VcsLogFilterCollection filters) {
        return new VcsLogManager.BaseVcsLogUiFactory<>(id, filters, manager.getUiProperties(), manager.getColorManager()) {
            @Override
            protected Ui createVcsLogUiImpl(String logId, VcsLogData data, MainVcsLogUiProperties properties, VcsLogColorManager colors, VisiblePackRefresherImpl refresher, VcsLogFilterCollection initial) {
                return new Ui(logId, data, colors, properties, refresher, initial);
            }
        };
    }

    static final class Ui extends VcsLogUiImpl {
        /** Null while the constructor above this one runs, and when the tree could not be made. */
        private JComponent withBranches;

        Ui(String id, VcsLogData data, VcsLogColorManager colors, MainVcsLogUiProperties properties, VisiblePackRefresherImpl refresher, VcsLogFilterCollection filters) {
            super(id, data, colors, properties, refresher, filters);
            try {
                withBranches = BranchTree.around(super.getMainComponent(), data, this, this);
            } catch (RuntimeException | LinkageError e) {
                Logger.getInstance(BranchLog.class).warn("The Log is shown without its branches", e);
            }
        }

        @Override
        public JComponent getMainComponent() {
            return withBranches == null ? super.getMainComponent() : withBranches;
        }
    }
}
