# Plastic Log

[Türkçe](README.tr.md)

Makes a Unity Version Control (Plastic SCM) project look and work like a Git project in Rider:

- **Log**: commit graph, branch/user/date/text/path filters, the files of a changeset and their diffs.
- **Show History** of a file or folder in Rider's own tabs, through renames, with "Compare Versions" and "Compare with Local".
- **Commit** tab: tick files, write the message, commit, instead of the old check-in dialog.
- **Branches**: a tree beside the Log, a button with the current branch in the main toolbar, switching and new branches.
- **Fetch** and **Update Project**, with the number of incoming changesets on the branch button.
- **Merge, Cherry-Pick, Revert, labels and shelves** from the right-click menus, with Rider's own window for conflicts.

It works next to the official Unity Version Control plugin and needs it. Local changes, undo and everything not listed here stay with the official plugin.

## Install

Needs Rider 2026.3 (build 263) or later, the official **Unity Version Control** plugin (Marketplace) and the `cm` client that comes with Unity Version Control. Tested on Windows only.

### From the plugin repository (recommended)

Updates arrive automatically through the IDE.

1. Rider → **Settings → Plugins → ⚙ → Manage Plugin Repositories… → +**, then add:
   ```
   https://github.com/sertacdincel-byte/rider-plastic-log/releases/latest/download/updatePlugins.xml
   ```
2. Search for *Plastic Log* in the **Marketplace** tab → **Install** → restart Rider.
3. Map the workspace to "Unity Version Control" under **Settings → Version Control → Directory Mappings**, if it is not yet.

### From disk

1. Download `PlasticLog-<version>.zip` from [Releases](https://github.com/sertacdincel-byte/rider-plastic-log/releases). Do not unzip it.
2. **Settings → Plugins → ⚙ → Install Plugin from Disk…** → pick the zip → restart.

Updates do not arrive automatically this way.

## Good to know

- The Log shows changeset 1873 as `00001873`. "Go to" takes `00001873` or the full name of a branch or label, not `1873`: Rider only looks for the start of a hash there. The text filter takes `1873` and `cs:1873`.
- A changeset without a comment shows "Merge X into Y", "Cherry-pick cs:N from X", "Revert cs:N" or "(no comment)"; Plastic itself stores nothing there.
- Cherry-picks are not lines in the graph, as in Git, but the path filter finds them. A merge that only took a file over is not part of that file's history, also as in Git.
- The history of a file that was renamed, or lies in a renamed folder, takes longer the first time: only the changesets themselves tell what it was called.
- Downloaded history and file contents are kept in Rider's system folder under `plastic-log`, 1 GB at most.

## The Commit tab

- A check-in goes straight to the server. There is no push, no amend and no committing of single lines: Plastic has none of them.
- Only ticked files go in. `cm` takes everything below a folder it is given, so a folder is left out of the command when something inside it is not ticked, and the check-in is refused when that is not possible. If a file still went in unticked, the commit notification names it.
- `CommitTab` replaces the class behind "Unity Version Control" with `CommitTabVcs`, a subclass of the official one, before the first project opens. When a future version of the official plugin does not fit, `idea.log` says so and the old check-in dialog returns.
- `PlasticCheckin` runs `cm add` and `cm checkin` itself. The official code adds new files only after it has returned, so a check-in right after it misses them, and it cannot check in files that were deleted or moved outside Rider.
- `Cm` refuses every command except the reading ones and those the plugin needs: `add`, `checkin`, `switch`, `undo`, `update --dontmerge`, `merge` inside the workspace, and creating branches, labels and shelves and deleting shelves.

## Branches

- Double click or Enter in the tree shows only that branch in the Log. The right-click menu switches, creates a branch, or marks a favorite. "New Branch from This Changeset" is in the menu of a commit in the Log.
- A new branch from the toolbar starts at the loaded changeset, so edited files can come along; one from the tree starts at the head of the selected branch.
- Edited and unversioned files stay in place when switching. Unlike Git, Plastic does not switch while something is added, moved, deleted or checked out; commit, undo or shelve it first.
- `Branches.obstacles` checks this before `cm switch` runs and names the files. That is necessary: cm brings back files deleted or moved by hand without a word, and leaves an edited file at its old revision when the other branch has a newer one; it then cannot be checked in.
- A file that was only saved again, without a change, is no obstacle: it is compared by content. Unity does that to hundreds of files, and the Commit tab lists them as changed.
- `BranchLog` steps aside in a project that also has Git roots; Git's own tree stays there. If the tree cannot be made, `idea.log` says so and the plain Log appears.

## Fetch and Update Project

- Plastic has no local copy of the history, so there is nothing like Git's fetch and no push. "Fetch" reads the history from the server into the Log; no file changes. "Update Project" is Git's pull: it brings the workspace to the newest changeset of its branch.
- Both are in the list of the branch button and beside the branch tree. Fetch is also in the Unity Version Control menu, Update Project in the main toolbar and on Rider's own shortcut. `↓3` on the branch button means three changesets are not in the workspace yet, as of the last time the Log was read.
- Local changes stay. Files changed on both sides are named first; if you agree they are shelved, the workspace is updated, and they are merged back, with Rider's window where both sides changed the same place. In that case the shelve stays on the server as a safety copy until you delete it.
- An update is refused, and nothing is touched, when something was deleted or moved by hand, an unversioned file is where a new one would go, or a file edited here was deleted on the server.
- `cm update` always runs with `--dontmerge`. Without it cm waits for its own merge window on a conflict, and when that is closed it leaves a workspace that claims to be up to date but lacks the other side's change; a check-in would then undo their work. "Update Workspace" of the official plugin is not changed by this plugin.

## Merge, cherry-pick, revert, labels, shelves

- Merge: right-click a branch in the tree. Cherry-Pick, Revert Changeset and New Label: right-click a commit in the Log. Shelve on Server: right-click changes in the Commit tab. Shelves on Server, Resolve Conflicts and Abort Merge: the Unity Version Control menu.
- **Nothing is checked in automatically.** The result waits in a change list of its own with a prepared message, beside your other edits. Plastic wants all changes of a merge in one check-in; unrelated edits may stay out.
- One merge at a time, and one changeset per cherry-pick: each has to be committed or aborted before the next. The workspace has to be on a branch and at its newest changeset.
- Before anything is changed, a preview tells which files would be touched. If one of them is edited here, or an unversioned file is in the way, the merge is refused and the files are named. A file that was only saved again does not count.
- Text conflicts open in Rider's three-pane window; for binary files choose a side. When a shelve is brought back, cm keeps the local version of a binary file without a word; the plugin shows these as conflicts too. When the same item was added, moved or deleted on both sides, one choice, mine or theirs, holds for all of them.
- Plastic remembers what was merged. Changes that were merged once and then reverted do not come in again with a second merge.
- The official plugin cannot read the local changes while a conflict is open and would show none; `ConflictChanges` lists them during that time.
- cm refuses a merge beside local edits unless `MergeWithPendingChanges` is on. The plugin does not touch your `client.conf`: it hands that one command a copy with the option on and without sign-in data.
- Shelving takes the files out of the workspace only after the shelve on the server was compared with them. Bringing a shelve back is a merge like the others; the shelve stays until it is deleted.
- `cm label create` moves a label that already exists without a word, so names are looked up first.

## Build

```powershell
./build.ps1      # run the tests, build build/distributions/PlasticLog-<ver>.zip
./release.ps1    # GitHub release with the zip and updatePlugins.xml
```

The build compiles with Rider's own JBR against its `lib` folder, without Gradle, and needs the official plugin installed. `release.ps1` takes the version from `plugin.xml` and the notes from `CHANGELOG.md`; it stops on uncommitted changes or an existing tag.

## Checks

`./build.ps1` runs the core tests, checks the module dependencies and lets a separate, windowless Rider load the plugin.

- `-Workspace <Plastic workspace>` also compares the core, the Log provider and the file history with a real workspace; that only reads.
- `-TestWorkspace <workspace>` also goes through the Commit tab's steps, Show History, branches, merges and shelves inside the separate Rider, and draws the Log to `build/rider/log.png`. `-TestPart commit`, `history`, `branches`, `merges`, `shelves`, `menus` or `updates` runs one part; the last four only run when named. **It checks in, merges and creates branches, labels and shelves**, so it only accepts a repository named `plasticlog-test-...` on the `local` server, with an empty `probe.sln` in the workspace. The history check expects the renames made by hand in `plasticlog-test-20261226` and fails in any other repository.
