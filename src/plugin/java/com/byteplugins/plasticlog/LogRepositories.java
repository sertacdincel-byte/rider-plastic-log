package com.byteplugins.plasticlog;

import com.byteplugins.plasticlog.core.Cm;
import com.byteplugins.plasticlog.core.CmException;
import com.byteplugins.plasticlog.core.Repository;
import com.byteplugins.plasticlog.core.Snapshot;
import com.byteplugins.plasticlog.core.Workspace;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/** The repository behind each workspace of a project and the history last read from it. */
@Service(Service.Level.PROJECT)
public final class LogRepositories {
    private static final long CACHE_LIMIT = 1L << 30;
    static final Runnable CHECK = ProgressManager::checkCanceled;

    static final class Root {
        private final Path path;
        private final ReentrantLock loading = new ReentrantLock();
        private volatile Read read;
        private volatile Loaded loaded;
        private volatile String user;

        private record Read(long at, FileTime selector, FileTime tree, Workspace workspace, CmException failure) {}

        private record Loaded(Repository repository, Snapshot snapshot, long at) {}

        private Root(Path path) {
            this.path = path;
        }

        /** Two small local reads at most; the Log asks for it while it sorts and paints. */
        Workspace workspace() throws CmException {
            long now = System.nanoTime();
            Read last = read;
            if (last == null || now - last.at > 1_000_000_000L) read = last = read(last, now);
            if (last.failure != null) throw last.failure;
            return last.workspace;
        }

        private Read read(Read last, long now) {
            FileTime selector = time(Workspace.selector(path)), tree = time(Workspace.tree(path));
            if (last != null && selector.equals(last.selector) && tree.equals(last.tree)) return new Read(now, selector, tree, last.workspace, last.failure);
            try {
                return new Read(now, selector, tree, Workspace.read(path), null);
            } catch (CmException e) {
                return new Read(now, selector, tree, null, e);
            }
        }

        Path path() {
            return path;
        }

        /** Reads the workspace anew, for use right after changing it. */
        Workspace workspaceNow() throws CmException {
            read = null;
            return workspace();
        }

        static Cm cm() {
            return new Cm(Cm.locate(), Path.of(PathManager.getSystemPath()));
        }

        /** Changes whenever Plastic changed what the workspace has loaded. */
        Object stamp() {
            return Map.entry(time(Workspace.selector(path)), time(Workspace.tree(path)));
        }

        private static FileTime time(Path p) {
            try {
                return Files.getLastModifiedTime(p);
            } catch (IOException e) {
                return FileTime.fromMillis(0);
            }
        }

        Repository repository() throws CmException {
            return repository(workspace().repository());
        }

        private Repository repository(String name) throws CmException {
            Loaded l = loaded;
            if (l != null && l.repository.name.equals(name)) return l.repository;
            Path base = Path.of(PathManager.getSystemPath(), "plastic-log");
            Path cache = base.resolve(UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)).toString());
            Repository r = new Repository(new Cm(Cm.locate(), base.getParent()), name, cache);
            AppExecutorUtil.getAppExecutorService().execute(() -> r.trim(CACHE_LIMIT));
            return r;
        }

        /** The history, read from the server unless it was read less than {@code maxAgeMillis} ago. */
        Snapshot snapshot(long maxAgeMillis) throws VcsException {
            long asked = System.nanoTime();
            try {
                String name = workspace().repository();
                Loaded l = loaded;
                if (fresh(l, name, asked, maxAgeMillis)) return l.snapshot;
                while (!loading.tryLock(50, java.util.concurrent.TimeUnit.MILLISECONDS)) CHECK.run();
                try {
                    l = loaded;
                    // Someone else may have read it while this call waited.
                    if (fresh(l, name, asked, maxAgeMillis)) return l.snapshot;
                    Repository r = repository(name);
                    long start = System.nanoTime();
                    Snapshot s = r.load(l != null && l.repository == r ? l.snapshot : null, CHECK);
                    loaded = new Loaded(r, s, start);
                    return s;
                } finally {
                    loading.unlock();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new VcsException(e);
            } catch (CmException e) {
                throw new VcsException(e.getMessage(), e);
            }
        }

        private static boolean fresh(Loaded l, String name, long asked, long maxAgeMillis) {
            return l != null && l.repository.name.equals(name) && asked - l.at <= maxAgeMillis * 1_000_000;
        }

        Snapshot snapshot() throws VcsException {
            return snapshot(Long.MAX_VALUE / 1_000_000);
        }

        /** The history in memory, or null. */
        Snapshot known() {
            Loaded l = loaded;
            return l == null ? null : l.snapshot;
        }

        String user() throws CmException {
            String u = user;
            if (u == null) user = u = repository().user(CHECK);
            return u;
        }
    }

    private final Map<String, Root> roots = new ConcurrentHashMap<>();

    Root root(VirtualFile root) {
        return roots.computeIfAbsent(root.getPath(), p -> new Root(Path.of(p)));
    }
}
