<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="src/plugin/resources/META-INF/pluginIcon_dark.svg">
  <img src="src/plugin/resources/META-INF/pluginIcon.svg" width="96" height="96" alt="Plastic Log icon">
</picture>

# Plastic Log

**Work with Unity Version Control (Plastic SCM) in Rider the way you work with Git.**

[![Latest release](https://img.shields.io/github/v/release/sertacdincel-byte/rider-plastic-log?label=release&color=3574F0)](https://github.com/sertacdincel-byte/rider-plastic-log/releases/latest) ![Rider 2026.3+](https://img.shields.io/badge/Rider-2026.3%2B-6C707E)

<b>English</b> · <a href="README.tr.md">Türkçe</a>

[Install](#install) · [Usage](#usage) · [Troubleshooting](#troubleshooting) · [Changelog](CHANGELOG.md)

</div>

## What it does

Rider has excellent tools for Git: the Log, the Commit tab, the branch tree. This plugin gives them to Unity Version Control projects too. It works next to the official Unity Version Control plugin and needs it; local changes, undo and everything not listed here stay with the official plugin.

## Features

| Feature | What you get |
|---|---|
| **Log** | Commit graph with branch, user, date, text and path filters, and the files and diffs of each changeset |
| **Show History** | The history of a file or folder, followed through renames |
| **Commit tab** | Tick files, write the message, commit |
| **Branches** | A tree beside the Log and a button in the toolbar, to switch and create branches |
| **Fetch and Update Project** | `↓3` on the branch button means three changesets are not in your workspace yet |
| **Merge and more** | Merge, cherry-pick, revert, labels and shelves, with Rider's own window for conflicts |

## Requirements

| What | Version or detail |
|---|---|
| **Rider** | 2026.3 (build 263) or later |
| **Official plugin** | **Unity Version Control**, from the Marketplace |
| **Client** | `cm`, which comes with Unity Version Control |
| **OS** | Tested on Windows only |

## Install

### Recommended: from the plugin repository

Set it up once, and updates arrive through Rider by themselves.

1. In Rider, open **Settings → Plugins**, click the **⚙** icon at the top and choose **Manage Plugin Repositories…**
2. Press **+**, paste this address and press **OK**:

   ```
   https://github.com/sertacdincel-byte/rider-plastic-log/releases/latest/download/updatePlugins.xml
   ```

3. In the **Marketplace** tab, search for **Plastic Log** and press **Install**.
4. Restart Rider.

**Have a version older than 0.6.0?** Rider does not update it by itself, because 0.6.0 has a new plugin id. Follow the steps above once; the new version takes the place of the old one.

**Does it work?** Open the **Log**: it should show the changesets of your workspace. If it does not, map the project folder to "Unity Version Control" under **Settings → Version Control → Directory Mappings**.

<details>
<summary><b>Install from a zip file</b></summary>

<br>

1. Download `PlasticLog-<version>.zip` from the [latest release](https://github.com/sertacdincel-byte/rider-plastic-log/releases/latest). Do not unzip it.
2. Choose **Settings → Plugins → ⚙ → Install Plugin from Disk…** and pick the zip.
3. Restart Rider.

Updates do not arrive by themselves this way.

</details>

<details>
<summary><b>Uninstall</b></summary>

<br>

**Settings → Plugins → Installed → Plastic Log → Uninstall**, then restart Rider.

</details>

## Usage

| To do this | Go here |
|---|---|
| Switch, create or merge a branch | Right-click it in the tree beside the Log, or use the branch button in the toolbar |
| Branch, cherry-pick, revert or label a changeset | Right-click it in the Log |
| Commit | The **Commit** tab |
| Get the newest changes | **Update Project** in the toolbar |
| Only refresh the history | **Fetch**, in the branch button's list or the Unity Version Control menu |
| Shelve changes | Right-click them in the Commit tab → **Shelve on Server...** |
| Bring back a shelve, resolve conflicts, abort a merge | The Unity Version Control menu |

## Good to know

- **A commit goes straight to the server.** There is no push, no amend and no committing of single lines, because Plastic has none of them.
- **Merge, cherry-pick and revert are not committed automatically.** The result waits in a change list of its own. Finish or abort one before you start the next.
- **Update Project keeps your changes.** If a file changed on both sides, you are asked first; yours is shelved, the workspace is updated and the shelve is merged back. If both changed the same place, the shelve stays on the server as a safety copy until you delete it.
- **Use Update Project, not "Update Workspace"** of the official plugin, which does not have these safeguards.
- Plastic does not switch branches while something is added, moved, deleted or checked out. Commit, undo or shelve it first. Edited files stay in place.
- The Log shows changeset 1873 as `00001873`. "Go to" needs that form; the text filter also takes `1873`.
- The history of a renamed file takes longer the first time.

More about the exact behaviour is in the [development notes](docs/DEVELOPMENT.md#behaviour-in-detail).

## Troubleshooting

| Symptom | What to do |
|---|---|
| The Log is empty or missing | Map the project folder to "Unity Version Control" under **Settings → Version Control → Directory Mappings**. |
| The old check-in dialog opens instead of the Commit tab | The installed version of the official plugin does not fit. `idea.log` says why. |
| A branch switch, merge or update is refused | The message names the files in the way. Commit, undo or shelve them and try again. |
| No branch tree beside the Log | In a project that also has Git roots, Git's own tree stays there. |
| *Plastic Log* is not in the Marketplace tab | Check the address under **Manage Plugin Repositories…**, and that your computer can reach github.com. |

Still stuck? Open **Help → Show Log in Explorer**, search `idea.log` for `plasticlog` and [open an issue](https://github.com/sertacdincel-byte/rider-plastic-log/issues).

## Development

Building, releasing and how the code works: [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md). What changed in each version: [CHANGELOG.md](CHANGELOG.md).
