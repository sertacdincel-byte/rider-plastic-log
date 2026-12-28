package com.byteplugins.plasticlog.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a workspace has loaded, read from its own files so that no cm command has to lock it.
 * {@code repository} is "name@server", {@code branch} is null when the workspace is not on a branch,
 * {@code changeset} is -1 when it could not be read.
 */
public record Workspace(String repository, String branch, int changeset) {
    private static final Pattern REPOSITORY = Pattern.compile("(?m)^\\s*rep(?:ository)?\\s+\"([^\"]+)\"");
    private static final Pattern BRANCH = Pattern.compile("\\b(?:smartbranch|branch|br)\\s+\"([^\"]+)\"");
    private static final byte[] TREE_MAGIC = "\u0017Plastic SCM wktree file".getBytes(StandardCharsets.US_ASCII);

    public static Path selector(Path root) {
        return root.resolve(".plastic").resolve("plastic.selector");
    }

    public static Path tree(Path root) {
        return root.resolve(".plastic").resolve("plastic.wktree");
    }

    public static Workspace read(Path root) throws CmException {
        String selector;
        try {
            selector = Files.readString(selector(root));
        } catch (IOException e) {
            throw new CmException("Cannot read the Plastic workspace of " + root, e);
        }
        int changeset = -1;
        try (InputStream in = Files.newInputStream(tree(root))) {
            changeset = loaded(in.readNBytes(64));
        } catch (IOException e) {
            // Without it the head of the branch stands in for the loaded changeset.
        }
        return parse(selector, changeset);
    }

    static Workspace parse(String selector, int changeset) throws CmException {
        Matcher r = REPOSITORY.matcher(selector);
        if (!r.find() || r.group(1).indexOf('@') < 1) throw new CmException("The workspace selector names no repository server");
        Matcher b = BRANCH.matcher(selector);
        return new Workspace(r.group(1), b.find() ? b.group(1) : null, changeset);
    }

    /** The tree file starts with its name, a version byte and the loaded changeset. */
    static int loaded(byte[] head) {
        int at = TREE_MAGIC.length + 1;
        if (head.length < at + 8) return -1;
        for (int i = 0; i < TREE_MAGIC.length; i++) if (head[i] != TREE_MAGIC[i]) return -1;
        long id = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).getLong(at);
        return id >= 0 && id < Changeset.MAX_ID ? (int) id : -1;
    }
}
