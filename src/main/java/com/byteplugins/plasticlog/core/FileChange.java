package com.byteplugins.plasticlog.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One changed file of a changeset. A side that does not exist has a null path.
 * {@code oldSpec} and {@code newSpec} are cm object specs without the repository; null when the side has no content to fetch.
 */
public record FileChange(String oldPath, String newPath, String oldSpec, String newSpec, boolean directory) {
    /** The before side is baserevid: on merges parentrevid belongs to the other contributor. */
    static final String FORMAT = "{status}|{type}|{revid}|{baserevid}|{srccmpath}|{dstcmpath}|{path}";

    private record Row(char status, char type, long revision, long base, String source, String path) {}

    /** {@code parent}: the changeset the output of "cm diff" compares with. */
    static List<FileChange> parse(String output, int parent) throws CmException {
        List<Row> rows = new ArrayList<>();
        for (String line : output.split("\r?\n")) if (!line.isBlank()) rows.add(row(line));

        Map<String, Row> changed = new HashMap<>(), added = new HashMap<>(), deleted = new HashMap<>();
        Set<String> moved = new HashSet<>(), parents = new HashSet<>();
        for (Row r : rows) {
            switch (r.status) {
                case 'C' -> changed.put(r.path, r);
                case 'A' -> added.put(r.path, r);
                case 'D' -> deleted.put(r.path, r);
                default -> moved.add(r.path);
            }
            for (int i = r.path.lastIndexOf('/'); i > 0; i = r.path.lastIndexOf('/', i - 1)) if (!parents.add(r.path.substring(0, i))) break;
        }
        List<FileChange> out = new ArrayList<>();
        for (Row r : rows) {
            boolean dir = r.type == 'D';
            // Folders matter only when nothing below them says the same: empty ones, and moves, which do not list the content.
            if (dir && (r.status == 'C' || r.status != 'M' && parents.contains(r.path))) continue;
            String now = dir ? null : spec(r, r.revision);
            switch (r.status) {
                case 'A' -> {
                    Row d = deleted.get(r.path);
                    if (d != null && (d.type == 'D') == dir) out.add(new FileChange(r.path, r.path, dir ? null : spec(d, d.revision), now, dir));
                    else out.add(new FileChange(null, r.path, null, now, dir));
                }
                case 'D' -> {
                    Row a = added.get(r.path);
                    if (a == null || (a.type == 'D') != dir) out.add(new FileChange(r.path, null, now, null, dir));
                }
                case 'C' -> {
                    if (!moved.contains(r.path)) out.add(new FileChange(r.path, r.path, spec(r, r.base), now, false));
                }
                default -> {
                    Row c = changed.get(r.path);
                    if (dir) out.add(new FileChange(r.source, r.path, null, null, true));
                    else if (c != null) out.add(new FileChange(r.source, r.path, spec(c, c.base), spec(c, c.revision), false));
                    // The row does not say which revision the old path had.
                    else out.add(new FileChange(r.source, r.path, r.type == 'X' ? null : "serverpath:" + r.source + "#cs:" + parent, now, false));
                }
            }
        }
        return out;
    }

    private static String spec(Row r, long revision) {
        return r.type == 'X' || revision < 0 ? null : "revid:" + revision;
    }

    private static Row row(String line) throws CmException {
        String[] p = line.split("\\|", 5);
        String[] paths = p.length < 5 ? new String[0] : p[4].split("\"\\|\"", -1);
        if (paths.length != 3 || p[0].length() != 1 || p[1].length() != 1 || "ACDM".indexOf(p[0].charAt(0)) < 0) throw new CmException("Unexpected line in the answer of cm diff: " + line);
        try {
            String source = paths[0].substring(1), path = paths[2].substring(0, paths[2].length() - 1);
            return new Row(p[0].charAt(0), p[1].charAt(0), Long.parseLong(p[2]), Long.parseLong(p[3]), source, path);
        } catch (RuntimeException e) {
            throw new CmException("Unexpected line in the answer of cm diff: " + line, e);
        }
    }
}
