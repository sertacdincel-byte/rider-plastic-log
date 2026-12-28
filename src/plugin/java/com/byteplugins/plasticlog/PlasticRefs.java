package com.byteplugins.plasticlog;

import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.project.Project;
import com.intellij.vcs.log.RefGroup;
import com.intellij.vcs.log.VcsLogRefManager;
import com.intellij.vcs.log.VcsLogStandardColors;
import com.intellij.vcs.log.VcsRef;
import com.intellij.vcs.log.VcsRefType;
import com.intellij.vcs.log.impl.SimpleRefGroup;
import com.intellij.vcs.log.impl.SimpleRefType;
import com.intellij.vcs.log.impl.SingletonRefGroup;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/** How branches, labels and the workspace's position are ordered and drawn. */
final class PlasticRefs implements VcsLogRefManager {
    static final VcsRefType HEAD = new SimpleRefType("HEAD", true, VcsLogStandardColors.Refs.TIP);
    static final VcsRefType BRANCH = new SimpleRefType("BRANCH", true, VcsLogStandardColors.Refs.BRANCH);
    static final VcsRefType LABEL = new SimpleRefType("LABEL", false, VcsLogStandardColors.Refs.TAG);
    private static final List<VcsRefType> TYPES = List.of(HEAD, BRANCH, LABEL);
    private static final String FAVORITE = "plasticlog.favorite.";

    private final PropertiesComponent settings;
    private final PlasticLogProvider provider;

    PlasticRefs(Project project, PlasticLogProvider provider) {
        this.settings = PropertiesComponent.getInstance(project);
        this.provider = provider;
    }

    /** Top-level branches keep the leftmost lines of the graph. */
    @Override
    public Comparator<VcsRef> getBranchLayoutComparator() {
        return Comparator.<VcsRef>comparingInt(r -> r.getType() == HEAD ? 1 : 0).thenComparingLong(r -> r.getName().chars().filter(c -> c == '/').count()).thenComparing(VcsRef::getName);
    }

    @Override
    public Comparator<VcsRef> getLabelsOrderComparator() {
        return Comparator.<VcsRef>comparingInt(r -> TYPES.indexOf(r.getType())).thenComparing(r -> !current(r)).thenComparing(VcsRef::getName);
    }

    private boolean current(VcsRef r) {
        return r.getType() == BRANCH && r.getName().equals(provider.getCurrentBranch(r.getRoot()));
    }

    @Override
    public List<RefGroup> groupForBranchFilter(Collection<? extends VcsRef> refs) {
        List<RefGroup> groups = new ArrayList<>();
        for (VcsRef r : sorted(refs)) if (r.getType().isBranch()) groups.add(new SingletonRefGroup(r));
        return groups;
    }

    @Override
    public List<RefGroup> groupForTable(Collection<? extends VcsRef> refs, boolean compact, boolean showTagNames) {
        List<VcsRef> sorted = sorted(refs);
        if (sorted.isEmpty()) return List.of();
        if (compact) {
            VcsRef first = sorted.size() > 1 && sorted.getFirst().getType() == HEAD ? sorted.get(1) : sorted.getFirst();
            return List.of(new SimpleRefGroup(shortName(first), sorted));
        }
        List<RefGroup> groups = new ArrayList<>();
        for (VcsRef r : sorted) groups.add(new SimpleRefGroup(r.getType() == LABEL && !showTagNames ? "" : shortName(r), new ArrayList<>(List.of(r))));
        return groups;
    }

    /** Branch names hold their whole ancestry; the last two parts tell "mainline/ios" from "devline/ios". */
    private static String shortName(VcsRef r) {
        if (r.getType() != BRANCH) return r.getName();
        String n = r.getName();
        int last = n.lastIndexOf('/'), before = last > 0 ? n.lastIndexOf('/', last - 1) : -1;
        return n.substring(before + 1);
    }

    private List<VcsRef> sorted(Collection<? extends VcsRef> refs) {
        List<VcsRef> l = new ArrayList<>(refs);
        l.sort(getLabelsOrderComparator());
        return l;
    }

    @Override
    public void serialize(DataOutput out, VcsRefType type) throws IOException {
        out.writeInt(TYPES.indexOf(type));
    }

    @Override
    public VcsRefType deserialize(DataInput in) throws IOException {
        int i = in.readInt();
        if (i < 0 || i >= TYPES.size()) throw new IOException("Unknown reference type " + i);
        return TYPES.get(i);
    }

    /** Chosen by the user; the current branch only counts as one in the Log. */
    boolean favorite(String branch) {
        return settings.getBoolean(FAVORITE + branch, false);
    }

    void favorite(String branch, boolean favorite) {
        settings.setValue(FAVORITE + branch, String.valueOf(favorite));
    }

    @Override
    public boolean isFavorite(VcsRef r) {
        return r.getType() == BRANCH && settings.getBoolean(FAVORITE + r.getName(), current(r));
    }

    @Override
    public void setFavorite(VcsRef r, boolean favorite) {
        if (r.getType() == BRANCH) settings.setValue(FAVORITE + r.getName(), String.valueOf(favorite));
    }
}
