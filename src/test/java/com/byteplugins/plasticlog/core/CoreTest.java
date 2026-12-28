package com.byteplugins.plasticlog.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Run by build.ps1; needs no test library and no server. */
public final class CoreTest {
    private static int failures;

    private static Changeset cs(int id, int parent, String branch, String comment) {
        return new Changeset(id, "%08x-0000-0000-0000-000000000000".formatted(id), parent, branch, "someone@example.com", id * 1000L, comment);
    }

    public static void main(String[] args) throws Exception {
        graph();
        changes();
        reading();
        workspace();
        checkin();
        merges();
        updates();
        branches();
        if (failures > 0) throw new AssertionError(failures + " failures");
        System.out.println("core tests passed");
    }

    private static void graph() {
        // 0 - 1 - 3 ---- 5      /main
        //      \- 2 - 4 -/      /main/task
        Snapshot s = new Snapshot(List.of(cs(0, -1, "/main", "root"), cs(1, 0, "/main", "one\r\ntwo\n"), cs(2, 1, "/main/task", " "), cs(3, 1, "/main", "x"), cs(4, 2, "/main/task", "y"), cs(5, 3, "/main", "")),
                List.of(new Snapshot.Merge(4, 5, false), new Snapshot.Merge(4, 5, false), new Snapshot.Merge(99, 5, false), new Snapshot.Merge(2, 3, true)), Map.of("/main", 5, "/main/task", 4, "/lost", 77), Map.of("v1", 3));
        eq("order", List.of(5, 4, 3, 2, 1, 0), s.changesets.stream().map(Changeset::id).toList());
        eq("merge parents", List.of(3, 4), s.parents(5));
        eq("first has no parent", List.of(), s.parents(0));
        eq("unknown head dropped", Set.of("/main", "/main/task"), s.branches.keySet());
        eq("reachable", Set.of(4, 2, 1, 0), s.reachable(List.of(4)));
        eq("containing merged", List.of("/main", "/main/task"), s.containingBranches(2));
        eq("containing", List.of("/main"), s.containingBranches(3));
        eq("merge message", "Merge /main/task into /main", s.message(s.get(5)));
        eq("no message", "(no comment)", s.message(s.get(2)));
        eq("message", "one\ntwo", s.message(s.get(1)));

        // The file changed in 1, was merged into 2, picked from there into 3 and 4, and from 3 into 5; 4 changed something else.
        Snapshot picks = new Snapshot(s.changesets, List.of(new Snapshot.Merge(3, 5, true), new Snapshot.Merge(2, 4, true), new Snapshot.Merge(2, 3, true), new Snapshot.Merge(1, 2, false)), Map.of(), Map.of());
        eq("cherry-picks", Set.of(3, 5), picks.cherryPicks(Set.of(1), Set.of(1, 2, 3, 5)));

        // A replicated repository can number a parent after its child.
        Snapshot odd = new Snapshot(List.of(cs(1, 7, "/a", "c"), cs(7, -1, "/a", "p")), List.of(), Map.of(), Map.of());
        eq("child first", List.of(1, 7), odd.changesets.stream().map(Changeset::id).toList());

        String hash = cs(1873, 1, "/a", "").hash();
        eq("hash length", 40, hash.length());
        eq("hash starts with the number", "00001873", hash.substring(0, 8));
        for (String ref : List.of("1873", "cs:1873", hash, " 1873 ")) eq("reference " + ref, 1873, Changeset.parse(ref));
        for (String ref : List.of("", "cs:", "/main", "v3.4", "123456789")) eq("no reference " + ref, -1, Changeset.parse(ref));
    }

    private static void changes() throws Exception {
        String diff = String.join("\r\n",
                "C|D|50|49|\"\"|\"\"|\"/A\"",
                "C|F|11|10|\"\"|\"\"|\"/A/changed.cs\"",
                "A|F|12|-1|\"\"|\"\"|\"/A/new.cs\"",
                "D|B|13|-1|\"\"|\"\"|\"/A/old.png\"",
                "M|F|14|-1|\"/A/was.cs\"|\"/B/is.cs\"|\"/B/is.cs\"",
                "M|F|21|-1|\"/A/both.cs\"|\"/B/both.cs\"|\"/B/both.cs\"",
                "C|F|22|20|\"\"|\"\"|\"/B/both.cs\"",
                "D|F|30|-1|\"\"|\"\"|\"/A/same.meta\"",
                "A|F|31|-1|\"\"|\"\"|\"/A/same.meta\"",
                "A|D|32|-1|\"\"|\"\"|\"/Empty\"",
                "A|D|33|-1|\"\"|\"\"|\"/Full\"",
                "A|F|34|-1|\"\"|\"\"|\"/Full/a b.txt\"",
                "M|D|35|-1|\"/X/dir\"|\"/Y/dir\"|\"/Y/dir\"",
                "A|X|-1|-1|\"\"|\"\"|\"/link\"", "");
        List<FileChange> expected = List.of(
                new FileChange("/A/changed.cs", "/A/changed.cs", "revid:10", "revid:11", false),
                new FileChange(null, "/A/new.cs", null, "revid:12", false),
                new FileChange("/A/old.png", null, "revid:13", null, false),
                new FileChange("/A/was.cs", "/B/is.cs", "serverpath:/A/was.cs#cs:7", "revid:14", false),
                new FileChange("/A/both.cs", "/B/both.cs", "revid:20", "revid:22", false),
                new FileChange("/A/same.meta", "/A/same.meta", "revid:30", "revid:31", false),
                new FileChange(null, "/Empty", null, null, true),
                new FileChange(null, "/Full/a b.txt", null, "revid:34", false),
                new FileChange("/X/dir", "/Y/dir", null, null, true),
                new FileChange(null, "/link", null, null, false));
        List<FileChange> got = new ArrayList<>(FileChange.parse(diff, 7));
        eq("changes", expected.size(), got.size());
        for (int i = 0; i < Math.min(expected.size(), got.size()); i++) eq("change " + i, expected.get(i), got.get(i));
        eq("no changes", List.of(), FileChange.parse("", 7));
        try {
            FileChange.parse("The workspace is busy", 7);
            eq("an unknown line is an error", "error", "accepted");
        } catch (CmException e) {
            // Expected.
        }
    }

    private static void reading() throws Exception {
        String xml = "\uFEFF<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n<PLASTICQUERY>\n  <CHANGESET>\n    <CHANGESETID>12</CHANGESETID>\n    <COMMENT>line &lt;1&gt; &amp; kaymal\u0131\nline 2&#x1;&#11;\u0002</COMMENT>\n"
                + "    <DATE>2026-12-25T18:00:00+03:00</DATE>\n    <OWNER>o</OWNER>\n    <BRANCH>/main</BRANCH>\n    <PARENT>-1</PARENT>\n    <GUID>0497EF04-4c81-4090-8458-649885400c84</GUID>\n  </CHANGESET>\n</PLASTICQUERY>";
        List<Changeset> l = Repository.changesets(Records.parse(xml));
        eq("one changeset", 1, l.size());
        eq("comment", "line <1> & kaymal\u0131\nline 2", l.getFirst().comment());
        eq("time", 1798210800000L, l.getFirst().time());
        eq("hash", "000000120497ef044c8140908458649885400c84", l.getFirst().hash());
        eq("no records", List.of(), Records.parse("<PLASTICQUERY></PLASTICQUERY>"));
    }

    private static void branches() throws Exception {
        eq("a good name", null, Branches.problem("\u015fube 1.2-x"));
        for (String bad : List.of("", " ", " a", "a ", "a/b", "a@b", "a#b", "a:b", "a?b", "a*b", "a'b", "a\"b", "a\nb")) if (Branches.problem(bad) == null) eq("refused name", bad, "accepted");
        String status = "CH|c:\\w s\\A\\edit.txt|False|NO_MERGES\r\nPR|C:\\w s\\new.txt|False|NO_MERGES\nMV|100%|C:\\w s\\old|C:\\w s\\now|True|NO_MERGES\nCO+CH|C:\\w s\\\u011f.txt|False|NO_MERGES\nLD|C:\\w s\\gone|True|NO_MERGES\n";
        List<Branches.Pending> pending = Branches.pending(status, java.nio.file.Path.of("C:\\w s"));
        eq("pending", List.of(new Branches.Pending("CH", "/A/edit.txt", null, false), new Branches.Pending("PR", "/new.txt", null, false), new Branches.Pending("MV", "/now", "/old", true),
                new Branches.Pending("CO+CH", "/\u011f.txt", null, false), new Branches.Pending("LD", "/gone", null, true)), pending);
        eq("what cm would refuse or undo", List.of("now (moved)", "\u011f.txt (checked out)", "gone (deleted)"), Branches.obstacles(pending, List.of(new FileChange("/x", "/x", null, null, false))));
        List<Branches.Pending> free = pending.subList(0, 2);
        eq("nothing in the way", List.of(), Branches.obstacles(free, List.of(new FileChange("/a/edit.txt.meta", null, null, null, false), new FileChange(null, "/new", null, null, true))));
        eq("the other branch has another version", 1, Branches.obstacles(free, List.of(new FileChange("/a/EDIT.txt", "/a/EDIT.txt", null, null, false))).size());
        eq("the folder is elsewhere on the other branch", 1, Branches.obstacles(free, List.of(new FileChange("/A", "/B", null, null, true))).size());
        eq("a file of the other branch has this name", 1, Branches.obstacles(free, List.of(new FileChange(null, "/new.txt", null, null, false))).size());
        Cm cm = new Cm("cm", java.nio.file.Path.of("."));
        for (List<String> args : List.of(List.of("branch", "delete", "x"), List.of("branch", "rename", "x", "y"), List.of("branch"), List.of("shelveset", "apply", "x"), List.of("label", "delete", "x"), List.of("merge", "cs:1", "--merge"))) {
            try {
                cm.write(args);
                eq("refused command", args, "accepted");
            } catch (IllegalArgumentException e) {
                // Expected.
            }
        }
    }

    private static void checkin() throws Exception {
        Checkin.Item folder = new Checkin.Item("C:/w/New", true), inside = new Checkin.Item("C:/w/New/a.txt", false), other = new Checkin.Item("C:/w/b.txt", false);
        eq("everything chosen", List.of("C:/w/New", "C:/w/New/a.txt"), Checkin.paths(List.of(folder, inside), List.of("C:/w/Newer/x.txt")));
        eq("a folder with something left out is not passed on", List.of("C:/w/New/a.txt", "C:/w/b.txt"), Checkin.paths(List.of(folder, inside, other), List.of("c:/w/new/left.txt")));
        try {
            Checkin.paths(List.of(folder, other), List.of("C:/w/New/left.txt"));
            eq("a folder alone cannot leave its content behind", "error", "accepted");
        } catch (CmException e) {
            // Expected.
        }
        String said = "CI_START\nSTAGE Confirming\nCO|c:\\w\nAD|c:\\w\\New\nAD|c:\\w\\New\\a.txt\nMV|c:\\w\\old.txt|c:\\w\\b.txt\nCH|c:\\w\\sneaky.txt\nCHANGESET|cs:15@br:/main@r@local|(mount:'/')\n";
        eq("what went in", new Checkin.Result(15, List.of("c:\\w\\sneaky.txt")), Checkin.result(said, List.of(inside, other)));
        try {
            new Cm("cm", java.nio.file.Path.of(".")).write(List.of("update", "x"));
            eq("other writing commands are refused", "error", "accepted");
        } catch (IllegalArgumentException e) {
            // Expected.
        }
    }

    private static void updates() throws Exception {
        List<FileChange> changes = List.of(new FileChange("/a/hit.txt", "/a/hit.txt", "", "", false), new FileChange("/a/gone.txt", null, "", null, false), new FileChange(null, "/a/new.txt", null, "", false),
                new FileChange("/a/old.txt", "/a/moved.txt", "", "", false), new FileChange("/dir", "/dir2", null, null, true));
        java.util.function.BiFunction<String, String, Updates.Plan> plan = (kind, path) -> Updates.plan(List.of(new Branches.Pending(kind, path, null, false)), changes, Set.of("/a/same.txt"));
        for (String free : List.of("CH /a/x.txt", "CO /a/x.txt", "AD /a/x.txt", "DE /a/x.txt", "MV /a/x.txt", "PR /a/x.txt", "MV /a/hit.txt")) {
            Updates.Plan p = plan.apply(free.substring(0, 2), free.substring(3));
            eq("no matter: " + free, true, p.same().isEmpty() && p.edits().isEmpty() && p.obstacles().isEmpty());
        }
        for (String bad : List.of("LD /a/x.txt", "LM /a/x.txt", "PR /a/new.txt", "AD /a/new.txt", "DE /a/hit.txt", "MV+CH /a/hit.txt", "CH /a/gone.txt", "CH /dir/x.txt", "MV /a/gone.txt"))
            eq("in the way: " + bad, 1, plan.apply(bad.substring(0, bad.indexOf(' ')), bad.substring(bad.indexOf(' ') + 1)).obstacles().size());
        for (String both : List.of("CH /A/hit.txt", "CO /a/hit.txt", "CO+CH /a/hit.txt", "CH /a/old.txt")) eq("on both sides: " + both, 1, plan.apply(both.substring(0, both.indexOf(' ')), both.substring(both.indexOf(' ') + 1)).edits().size());
        Updates.Plan again = Updates.plan(List.of(new Branches.Pending("CH", "/a/hit.txt", null, false), new Branches.Pending("CO", "/a/gone.txt", null, false)), changes, Set.of("/a/hit.txt", "/a/gone.txt"));
        eq("only saved again", List.of(2, 0, 0), List.of(again.same().size(), again.edits().size(), again.obstacles().size()));
        try {
            new Cm("cm", java.nio.file.Path.of(".")).write(List.of("update", "x", "--noinput"));
            eq("an update that opens cm's own window", "error", "accepted");
        } catch (IllegalArgumentException e) {
            // Expected.
        }
    }

    private static void merges() throws Exception {
        String conflicts = "DIR_CONFLICT|EVIL|Evil twin conflict|Long.|Added /a/new.txt|Added /a/new.txt|634|False|ADD|/a/new.txt|ADD|/a/new.txt\nFILE_SRC|/a/p q.txt|68|70|624\nDIS_OP_WARN|CHG|/a/x\nAPPLY|MV|/a/r.txt|/a/s.txt\nAPPLY|ADD|/a/n\u011f.txt\nFILE_CONFLICT|/a/pic.bin|68|69|72|623\nFILE_CONFLICT|/a/t.txt|68|-4|72|626\n";
        Merges.Report p = Merges.report(new Cm.Answer(0, conflicts), false);
        eq("touched", new java.util.LinkedHashSet<>(List.of("/a/new.txt", "/a/p q.txt", "/a/r.txt", "/a/s.txt", "/a/n\u011f.txt", "/a/pic.bin", "/a/t.txt")), p.touched());
        eq("new ones", Set.of("/a/s.txt", "/a/n\u011f.txt"), p.arriving());
        eq("structure", List.of("Evil twin conflict: theirs Added /a/new.txt, mine Added /a/new.txt"), p.structure());
        eq("a shelved side", "rev:itemid:626#sh:4", p.conflicts().get(1).spec(p.conflicts().get(1).source()));
        eq("a changeset side", "rev:itemid:626#cs:72", p.conflicts().get(1).spec(p.conflicts().get(1).destination()));
        Merges.Report done = Merges.report(new Cm.Answer(1, conflicts + "DO_MERGE|c:\\w\\a\\t.txt\nCONFLICT_MARKERS|/a/t.txt\nUNRESOLVED|/a/pic.bin|binary\n"), true);
        eq("left open", Set.of("/a/t.txt"), done.open());
        eq("left binary", Set.of("/a/pic.bin"), done.binary());
        eq("nothing to do", true, Merges.report(new Cm.Answer(0, "STATUS|ALREADY_CONNECTED|No merges detected\n"), false).already());
        for (Cm.Answer bad : List.of(new Cm.Answer(1, ""), new Cm.Answer(1, "There are 2 directory conflicts"), new Cm.Answer(1, conflicts), new Cm.Answer(0, "Error: Value cannot be null. (Parameter 'key')\n" + conflicts))) {
            try {
                Merges.report(bad, true);
                eq("a failed merge", "error", "accepted " + bad);
            } catch (CmException e) {
                // Expected.
            }
        }

        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("plasticlog"), file = dir.resolve("m/x.txt");
        Merges.Running r = new Merges.Running(new Merges.Source(Merges.Kind.REVERT, 7), "Revert | cs:7", "dst", true, true, done.touched(), done.conflicts(), done.open(), done.binary());
        r.save(file);
        eq("noted down and read again", r, Merges.Running.load(file));
        eq("no note", null, Merges.Running.load(dir.resolve("none")));
        eq("resolved one by one", true, r.without("/a/t.txt").without("/a/pic.bin").resolved());
        java.nio.file.Files.createDirectories(dir.resolve("a"));
        java.nio.file.Files.writeString(dir.resolve("a/t.txt"), "x\n<<<<<<< destination: /a/t.txt\n");
        eq("markers still there", Set.of("/a/t.txt"), r.now(dir).open());
        java.nio.file.Files.writeString(dir.resolve("a/t.txt"), "x\n");
        eq("markers removed by hand", Set.of(), r.now(dir).open());

        java.nio.file.Files.writeString(dir.resolve("a/n\u011f.txt"), "in the way");
        eq("an ignored file in the way", List.of("a/n\u011f.txt (ignored here, but part of the merge)"), Merges.obstacles(dir, p, List.of(), Set.of()));
        java.nio.file.Files.delete(dir.resolve("a/n\u011f.txt"));
        List<Branches.Pending> pending = Branches.pending("CH|C:\\w\\A\\T.txt|False|NO_MERGES\nCH|C:\\w\\a\\p q.txt|False|NO_MERGES\nPR|C:\\w\\a\\n\u011f.txt|False|NO_MERGES\nLD|C:\\w\\a\\pic.bin|False|NO_MERGES\nLD|C:\\w\\elsewhere|True|NO_MERGES\nCO|C:\\w\\a|True|NO_MERGES\nPR|C:\\w\\a\\own|True|NO_MERGES\nCONFLICT_MARKERS|/a/t.txt\n", java.nio.file.Path.of("C:\\w"));
        eq("what collides", List.of("A/T.txt (changed here and part of the merge)", "a/n\u011f.txt (not added here, but part of the merge)", "a/pic.bin (deleted here and part of the merge)"), Merges.obstacles(dir, p, pending, Set.of("/a/p q.txt")));
        List<Branches.Pending> merged = Branches.pending("CO+RP|C:\\w\\a\\t.txt|False|Merge from 73\nCH|C:\\w\\z.txt|False|NO_MERGES\nCO|C:\\w\\a\\pic.bin|False|NO_MERGES\n", java.nio.file.Path.of("C:\\w"));
        eq("recognised as merged", List.of(true, false, false), merged.stream().map(Branches.Pending::merged).toList());
        eq("what belongs to the merge", List.of("/a/t.txt", "/a/pic.bin"), Merges.part(r, merged).stream().map(Branches.Pending::path).toList());

        String own = "<?xml version=\"1.0\"?>\n<ClientConfigData>\n  <Language>en</Language>\n  <WorkspaceServer>x</WorkspaceServer>\n  <WorkingMode>SSO</WorkingMode>\n  <SecurityConfig>::0:me:SECRET</SecurityConfig>\n  <MergeWithPendingChanges>no</MergeWithPendingChanges>\n</ClientConfigData>";
        String settings = Merges.settings(own);
        eq("settings without signing in", true, !settings.contains("SECRET") && !settings.contains("SSO") && settings.contains("<Language>en</Language>") && settings.contains("<WorkspaceServer>x<") && settings.contains(">yes</MergeWithPendingChanges>") && !settings.contains(">no<") && settings.strip().endsWith("</ClientConfigData>"));
        eq("settings without any", true, Merges.settings("").contains("<WorkspaceServer>local<"));

        Snapshot s = new Snapshot(List.of(cs(0, -1, "/main", ""), cs(1, 0, "/main/t", "two\nmore"), cs(2, 0, "/main", ""), cs(3, 2, "/main", ""), cs(4, 3, "/main", "")),
                List.of(new Snapshot.Merge(1, 2, true), new Snapshot.Merge(2, 3, true, true)), Map.of(), Map.of("v1", 1));
        eq("a cherry-pick without a comment", "Cherry-pick cs:1 from /main/t: two", s.message(s.get(2)));
        eq("a revert without a comment", "Revert cs:2", s.message(s.get(3)));
        eq("nothing known", "(no comment)", s.message(s.get(4)));
        eq("a good label", null, Labels.problem("s\u00fcr\u00fcm 1.0/a"));
        for (String bad : List.of("", " a", "a@b", "a#b", "a:b", "a?b", "a'b", "a\"b", "a\nb")) if (Labels.problem(bad) == null) eq("refused label", bad, "accepted");
        try {
            Labels.create(new Cm("does-not-exist", dir), "r@local", "V1", 2, s);
            eq("an existing label", "error", "accepted");
        } catch (CmException e) {
            eq("an existing label is not moved", true, e.getMessage().contains("already a label v1 on cs:1"));
        }
    }

    private static void workspace() throws Exception {
        eq("smart branch", new Workspace("Game@org@cloud", "/main/a b", 5), Workspace.parse("repository \"Game@org@cloud\"\n  path \"/\"\n    smartbranch \"/main/a b\"\n", 5));
        eq("on a changeset", new Workspace("Game@host:8087", null, -1), Workspace.parse("rep \"Game@host:8087\"\n  path \"/\"\n    changeset \"12\"\n", -1));
        byte[] tree = new byte[64];
        byte[] name = "\u0017Plastic SCM wktree file\u0008".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(name, 0, tree, 0, name.length);
        tree[name.length] = 0x51;
        tree[name.length + 1] = 0x07;
        eq("loaded changeset", 1873, Workspace.loaded(tree));
        eq("another file", -1, Workspace.loaded(new byte[64]));
        eq("short file", -1, Workspace.loaded(new byte[3]));
    }

    private static void eq(String what, Object expected, Object got) {
        if (Objects.equals(expected, got)) return;
        failures++;
        System.out.println("FAILED " + what + "\n  expected " + expected + "\n  got      " + got);
    }
}
