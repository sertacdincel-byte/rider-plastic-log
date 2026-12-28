package com.byteplugins.plasticlog.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/** Checks in exactly the chosen changes. cm takes everything below a folder it is given, wanted or not. */
public final class Checkin {
    /** {@code path}: absolute; the new one of a moved item, the old one of a deleted item. */
    public record Item(String path, boolean directory) {}

    /** {@code extra}: files that went in without being chosen. */
    public record Result(int changeset, List<String> extra) {}

    private Checkin() {}

    /** {@code others}: the paths of the pending changes that were not chosen. */
    public static Result run(Cm cm, List<Item> chosen, Collection<String> others, String comment) throws CmException {
        List<String> args = new ArrayList<>(List.of("checkin", "--all", "--machinereadable", "--fieldseparator=|"));
        Path message = null;
        try {
            message = Files.createTempFile("plasticlog", ".txt");
            Files.writeString(message, comment, StandardCharsets.UTF_8);
            args.add("--commentsfile=" + message);
            args.addAll(paths(chosen, others));
            return result(cm.write(args), chosen);
        } catch (IOException e) {
            throw new CmException("Cannot write the check-in comment", e);
        } finally {
            try {
                if (message != null) Files.deleteIfExists(message);
            } catch (IOException e) {
                // A temporary file; the system removes it.
            }
        }
    }

    /** Folders above a path that are not controlled yet are added with it, their other content is not. */
    public static void add(Cm cm, List<String> paths) throws CmException {
        if (paths.isEmpty()) return;
        List<String> args = new ArrayList<>(List.of("add"));
        paths.stream().sorted().forEach(args::add);
        cm.write(args);
    }

    static List<String> paths(List<Item> chosen, Collection<String> others) throws CmException {
        List<String> out = new ArrayList<>();
        for (Item i : chosen) {
            String left = i.directory ? others.stream().filter(o -> below(o, i.path)).findFirst().orElse(null) : null;
            if (left == null) out.add(i.path);
            // cm adds the folder itself when what is chosen inside needs it, and refuses when it cannot be taken apart.
            else if (chosen.stream().noneMatch(c -> below(c.path, i.path)))
                throw new CmException("The folder " + i.path + " cannot be checked in without its content. Also select " + left + " or leave the folder out.");
        }
        return out;
    }

    static Result result(String output, List<Item> chosen) {
        int changeset = -1;
        List<String> extra = new ArrayList<>();
        for (String line : output.split("\\R")) {
            String[] f = line.split("\\|");
            if (f.length < 2) continue;
            if (f[0].equals("CHANGESET")) {
                int at = f[1].indexOf('@');
                changeset = Changeset.parse(at < 0 ? f[1] : f[1].substring(0, at));
            } else if (List.of("AD", "CO", "CH", "DE", "MV", "RP", "CP").contains(f[0])) {
                String path = f[f.length - 1];
                boolean wanted = chosen.stream().anyMatch(c -> same(c.path, path) || below(c.path, path) || c.directory && f[0].equals("DE") && below(path, c.path));
                if (!wanted && !Files.isDirectory(Path.of(path))) extra.add(path);
            }
        }
        return new Result(changeset, extra);
    }

    private static boolean same(String a, String b) {
        return key(a).equals(key(b));
    }

    private static boolean below(String path, String folder) {
        return key(path).startsWith(key(folder) + "/");
    }

    private static String key(String path) {
        return path.replace('\\', '/').toLowerCase(Locale.ROOT);
    }
}
