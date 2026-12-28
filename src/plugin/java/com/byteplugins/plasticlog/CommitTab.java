package com.byteplugins.plasticlog;

import com.intellij.ide.AppLifecycleListener;
import com.intellij.ide.plugins.PluginManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.vcs.impl.VcsEP;

import java.util.List;

/** Puts {@link CommitTabVcs} in the place of the official version control before the first project opens. Without it everything stays official. */
public final class CommitTab implements AppLifecycleListener {
    private static final Logger LOG = Logger.getInstance(CommitTab.class);
    private static final String OFFICIAL = "com.unity.versioncontrol.application.PlasticVcs";

    @Override
    public void appFrameCreated(List<String> commandLineArgs) {
        install();
    }

    static boolean install() {
        PluginDescriptor own = PluginManager.getPluginByClass(CommitTab.class);
        for (VcsEP ep : VcsEP.EP_NAME.getExtensionList()) {
            if (own == null || !OFFICIAL.equals(ep.vcsClass)) continue;
            ep.vcsClass = CommitTabVcs.class.getName();
            ep.setPluginDescriptor(own);
            LOG.info("Commit tab enabled for " + ep.name);
            return true;
        }
        LOG.warn("The official Unity Version Control plugin is not as expected; the Commit tab stays off");
        return false;
    }
}
