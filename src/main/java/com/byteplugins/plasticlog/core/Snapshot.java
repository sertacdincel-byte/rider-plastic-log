package com.byteplugins.plasticlog.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;

/** The history of a repository at one moment. Changesets are listed newest first, children before parents. */
public final class Snapshot {
    /** Cherry-picks are not part of the graph, as in git. */
    public record Merge(int source, int target, boolean cherryPick, boolean revert) {
        public Merge(int source, int target, boolean cherryPick) {
            this(source, target, cherryPick, false);
        }
    }

    public final List<Changeset> changesets;
    /** Heads by branch name and changesets by label name. */
    public final Map<String, Integer> branches, labels;
    final List<Merge> merges;
    private final Map<Integer, Changeset> byId = new HashMap<>();
    private final Map<Integer, List<Integer>> parents = new HashMap<>();
    private final Map<Integer, List<Merge>> picks = new HashMap<>();

    public Snapshot(Collection<Changeset> all, List<Merge> merges, Map<String, Integer> branches, Map<String, Integer> labels) {
        this.merges = List.copyOf(merges);
        for (Changeset c : all) byId.put(c.id(), c);
        Map<Integer, Set<Integer>> links = new HashMap<>();
        for (Changeset c : byId.values()) {
            Set<Integer> p = links.computeIfAbsent(c.id(), k -> new java.util.LinkedHashSet<>());
            if (byId.containsKey(c.parent())) p.add(c.parent());
        }
        for (Merge m : merges) if (!m.cherryPick && m.source != m.target && byId.containsKey(m.source) && byId.containsKey(m.target)) links.get(m.target).add(m.source);
        for (Merge m : merges) if (m.cherryPick) picks.computeIfAbsent(m.target, k -> new ArrayList<>()).add(m);
        links.forEach((id, p) -> parents.put(id, List.copyOf(p)));
        this.changesets = sort();
        this.branches = known(branches);
        this.labels = known(labels);
    }

    private Map<String, Integer> known(Map<String, Integer> refs) {
        Map<String, Integer> m = new TreeMap<>(refs);
        m.values().removeIf(id -> !byId.containsKey(id));
        return java.util.Collections.unmodifiableMap(m);
    }

    private List<Changeset> sort() {
        Map<Integer, Integer> children = new HashMap<>();
        parents.values().forEach(p -> p.forEach(id -> children.merge(id, 1, Integer::sum)));
        PriorityQueue<Integer> ready = new PriorityQueue<>(java.util.Comparator.reverseOrder());
        for (Integer id : byId.keySet()) if (!children.containsKey(id)) ready.add(id);
        List<Changeset> out = new ArrayList<>(byId.size());
        while (!ready.isEmpty()) {
            int id = ready.poll();
            out.add(byId.get(id));
            for (int p : parents.get(id)) if (children.merge(p, -1, Integer::sum) == 0) ready.add(p);
        }
        if (out.size() != byId.size()) throw new IllegalStateException("the changesets form a loop");
        return List.copyOf(out);
    }

    public Changeset get(int id) {
        return byId.get(id);
    }

    public List<Integer> parents(int id) {
        return parents.getOrDefault(id, List.of());
    }

    /** The given changesets and everything they contain. */
    public Set<Integer> reachable(Collection<Integer> heads) {
        Set<Integer> seen = new HashSet<>();
        List<Integer> todo = new ArrayList<>(heads);
        while (!todo.isEmpty()) {
            int id = todo.removeLast();
            if (byId.containsKey(id) && seen.add(id)) todo.addAll(parents(id));
        }
        return seen;
    }

    public List<String> containingBranches(int id) {
        Set<Integer> later = new HashSet<>(Set.of(id));
        for (Changeset c : changesets.reversed()) if (parents(c.id()).stream().anyMatch(later::contains)) later.add(c.id());
        return branches.entrySet().stream().filter(e -> later.contains(e.getValue())).map(Map.Entry::getKey).toList();
    }

    /** The comment, or a stand-in when there is none: a Log of empty rows cannot be read. */
    public String message(Changeset c) {
        if (!c.comment().isBlank()) return c.comment().strip().replace("\r\n", "\n");
        Set<String> from = new java.util.LinkedHashSet<>();
        for (int p : parents(c.id())) if (p != c.parent()) from.add(get(p).branch());
        if (!from.isEmpty()) return "Merge " + String.join(", ", from) + " into " + c.branch();
        List<Merge> picked = picks.getOrDefault(c.id(), List.of()).stream().sorted(java.util.Comparator.comparingInt(Merge::source)).toList();
        if (picked.isEmpty()) return "(no comment)";
        Merge first = picked.getFirst();
        Changeset source = byId.get(first.source);
        String what = (first.revert ? "Revert " : "Cherry-pick ") + String.join(", ", picked.stream().map(m -> "cs:" + m.source).distinct().toList());
        if (source == null) return what;
        if (!first.revert) what += " from " + source.branch();
        return picked.size() > 1 || source.comment().isBlank() ? what : what + ": " + source.comment().strip().lines().findFirst().orElse("");
    }

    /**
     * The cherry-picks missing from a file's history. Plastic lists the changesets that made a revision of the file, but a
     * cherry-pick usually takes an existing revision over. {@code folder}: the changesets that changed something in the file's folder.
     */
    Set<Integer> cherryPicks(Set<Integer> history, Set<Integer> folder) {
        Set<Integer> changed = new HashSet<>(history), picked = new HashSet<>();
        List<Merge> links = new ArrayList<>(merges);
        // A link's source is older than its target, so in this order one pass follows chains of them.
        links.sort(java.util.Comparator.comparingInt(Merge::target));
        for (Merge m : links) {
            if (!changed.contains(m.source) || !folder.contains(m.target) || !byId.containsKey(m.target)) continue;
            changed.add(m.target);
            if (m.cherryPick && !history.contains(m.target)) picked.add(m.target);
        }
        return picked;
    }

    static Map<String, Integer> refs(List<Map<String, String>> records) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (Map<String, String> r : records) m.put(r.getOrDefault("NAME", ""), number(r.get("CHANGESET")));
        return m;
    }

    static int number(String s) {
        try {
            return s == null ? -1 : Integer.parseInt(s.strip());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
