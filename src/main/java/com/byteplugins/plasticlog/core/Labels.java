package com.byteplugins.plasticlog.core;

import java.util.List;

/** Labels, the tags of Plastic. */
public final class Labels {
    private Labels() {}

    /** What is wrong with the name of a new label, or null. */
    public static String problem(String name) {
        if (name.isBlank()) return "Enter a name";
        if (!name.equals(name.strip())) return "The name cannot start or end with a space";
        for (char c : name.toCharArray()) if ("@#:\"?'".indexOf(c) >= 0 || c < ' ') return "The name cannot contain " + (c < ' ' ? "control characters" : c);
        return null;
    }

    /** {@code now}: the history as it is on the server at this moment; cm would silently move a label that exists. */
    public static void create(Cm cm, String repository, String name, int changeset, Snapshot now) throws CmException {
        String problem = problem(name);
        if (problem != null) throw new CmException(problem);
        for (String l : now.labels.keySet()) if (l.equalsIgnoreCase(name)) throw new CmException("There is already a label " + l + " on cs:" + now.labels.get(l));
        cm.write(List.of("label", "create", "lb:" + name + "@" + repository, "cs:" + changeset + "@" + repository));
    }
}
