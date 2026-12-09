package app.katty.terminals

import app.katty.core.GitStatusReader
import app.katty.core.GitTree
import com.sun.nio.file.ExtendedWatchEventModifier
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.ClosedWatchServiceException
import java.nio.file.FileSystems
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_DELETE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.nio.file.StandardWatchEventKinds.OVERFLOW
import java.nio.file.WatchEvent
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

private val logger = LoggerFactory.getLogger("app.katty.terminals.GitTreeWatcher")

/**
 * Tells when what `git status` says of a working tree may have changed: a file of the tree (an agent, an IDE, another terminal writes it, while
 * the shell of the terminal says nothing), or what git keeps of it (its `HEAD`, its index, its refs, what it is in the middle of).
 *
 * The tree is watched **with all its folders** ([ExtendedWatchEventModifier.FILE_TREE]), which the JetBrains Runtime's watch service of macOS
 * (`MacOSXWatchService`, FSEvents) does with one stream for the whole tree: measured, an edit four folders down was told in about 350 ms, and the
 * ~5 900 files of Ghostty took 64 ms to register, with no thread more. Windows' does it too.
 *
 * **Linux's refuses it**: inotify watches one folder, not what is under it, and the JDK does not do it for us. There, the tree is watched
 * **folder by folder** ([Folders.EACH]), as the watchers of other languages do on Linux, but **only the folders that git does not ignore**
 * (what [GitStatusReader.ignoredFolders] gives, for the tree and for each repository in it): what happens in `build/` or `node_modules/` never
 * changes what `git status` says, and those hold most of the folders (64 of 2 900 for KaTTY after a build, measured). Each folder costs one of
 * the inotify watches of the user (`max_user_watches`, which the IDEs use too): all the trees together take at most [budget], and a tree that
 * would take more (or that inotify refuses) is watched as another JDK's (its root, and its git directory), which [Watching.recursive] says, for
 * the reader to poll. A folder that appears is registered, walked for what was made in it before, and the tree is told; a `.gitignore` that
 * changes makes the folders be looked for again.
 *
 * Another JDK (its `PollingWatchService`, which polls each folder that is registered) has only the root of the tree watched, which tells nothing
 * of it, and [Watching.recursive] says so.
 *
 * A linked working tree, or a submodule, has its git directory outside it: that directory is watched too, and so are the refs that its trees share.
 * What git writes that says nothing of the status (its objects, its logs, its locks, the file system monitor's daemon) is not told.
 *
 * There is one [WatchService] for all, made at the first watch, with a thread of its own, and one registration for each folder, shared by whoever
 * watches it.
 *
 * @param folders How the folders of a tree are watched.
 * @param ignoredFolders The folders that git ignores in a repository, `null` when it cannot say.
 * @param budget How many folders the trees watched folder by folder may take, in all.
 */
internal class GitTreeWatcher(
    private val folders: Folders = Folders.AUTO,
    private val ignoredFolders: (Path) -> List<Path>? = { GitStatusReader.ignoredFolders(it) },
    private val budget: Int = defaultBudget(),
) : AutoCloseable {
    /** How the folders of a tree are watched. */
    enum class Folders {
        /** In one registration ([ExtendedWatchEventModifier.FILE_TREE]) when the service takes it, else [EACH] on Linux, else [ROOT]. */
        AUTO,

        /** Folder by folder, what Linux does: the tests run it on every system. */
        EACH,

        /** Only the root: what another JDK does. */
        ROOT,
    }

    /** What [watch] gives: whether the whole tree is watched, which may stop being true, and how to stop. */
    class Watching(private val isRecursive: () -> Boolean, private val stop: () -> Unit) : AutoCloseable {
        val recursive: Boolean get() = isRecursive()

        override fun close() = stop()
    }

    // What a group watches: the root of a tree, a git directory that is outside its tree, the one that trees share, or their refs.
    private enum class Role(val recursive: Boolean) { TREE(true), GIT_DIR(false), COMMON_DIR(false), REFS(true) }

    // The watch of a directory for a role, shared by whoever watches it.
    private class Group(val directory: Path, val role: Role) {
        val listeners = ArrayList<() -> Unit>()

        // The folders it has registered.
        val folders = HashSet<Path>()

        // Whether it has all the folders that it should: false for a tree of which only the root is watched.
        @Volatile
        var recursive = !role.recursive

        // Watched folder by folder, which [reconcile] keeps up with.
        var eachFolder = false

        // A tree that took too many folders: only its root and its git directory are watched now, for good.
        var reduced = false

        // Git could not say which folders it ignores: only the root and the git directory are watched until it can.
        var unknown = false

        // A reconciliation is waiting to run, and when the last one ran.
        var pending = false
        var lastReconcile = 0L
    }

    // The folders that a group should have: [Some] of them, more than the budget, or not known since git could not say which it ignores.
    private sealed interface Wanted {
        class Some(val folders: Set<Path>) : Wanted

        data object TooMany : Wanted

        data object Unknown : Wanted
    }

    // A registered folder: its key is the service's for that folder, which every group that wants the folder shares.
    private class Folder(val path: Path, val key: WatchKey) {
        val owners = HashSet<Group>()
    }

    private var service: WatchService? = null
    private val groups = HashMap<Pair<Path, Role>, Group>()
    private val byPath = HashMap<Path, Folder>()
    private val byKey = HashMap<WatchKey, Folder>()
    private var closed = false

    // What walks a tree and runs git, which takes long: never under the monitor, which the thread of the events takes for each.
    private val registering = ReentrantLock()

    // Where the folders of a tree are looked for again, after a folder appeared or went, or a `.gitignore` changed: made when it is first needed.
    private var reconciler: ScheduledExecutorService? = null

    /** The folders that are registered, for the tests. */
    internal fun registeredFolders(): Set<Path> = synchronized(this) { byPath.keys.toSet() }

    /**
     * Calls [onChange] on the watcher's thread whenever something of [tree] changes that may change its status, until what it returns is closed.
     * It returns `null` when the tree itself cannot be watched. It reads the file system, and may run git: not on the UI thread.
     */
    fun watch(tree: GitTree, onChange: () -> Unit): Watching? {
        val wanted = buildList {
            add(tree.root to Role.TREE)
            if (tree.gitDirOutside) {
                add(tree.gitDir to Role.GIT_DIR)
                if (tree.commonDir != tree.gitDir) add(tree.commonDir to Role.COMMON_DIR)
                add(tree.commonDir.resolve("refs") to Role.REFS)
            }
        }
        registering.withLock {
            val service = synchronized(this) {
                if (closed) return null
                service ?: start()
            } ?: return null
            val made = ArrayList<Group>()
            for ((directory, role) in wanted) {
                val group = group(service, directory, role, onChange)
                if (group == null) {
                    // Without its tree there is nothing to tell; a git directory that cannot be watched only loses what happens in it.
                    if (role == Role.TREE) {
                        synchronized(this) { made.forEach { stop(it, onChange) } }
                        return null
                    }
                    continue
                }
                made += group
            }
            val recursive = made.filter { it.role.recursive }
            return Watching({ recursive.all { it.recursive } }) { synchronized(this) { made.forEach { stop(it, onChange) } } }
        }
    }

    // The group of [directory] for [role], made when there is none, with [onChange] among its listeners: added where the group is found, so that
    // another tree that stops meanwhile does not drop it. Under [registering].
    private fun group(service: WatchService, directory: Path, role: Role, onChange: () -> Unit): Group? {
        // The same folder by two paths would be two registrations of one key.
        val real = try {
            directory.toRealPath()
        } catch (e: IOException) {
            return null
        }
        synchronized(this) {
            groups[real to role]?.let {
                it.listeners += onChange
                return it
            }
        }
        val group = Group(real, role)
        group.listeners += onChange
        if (!role.recursive) {
            synchronized(this) {
                if (register(service, real, group) != Registered.YES) return null
                groups[real to role] = group
            }
            return group
        }
        val inOne = when (folders) {
            Folders.ROOT -> false
            Folders.EACH -> {
                group.eachFolder = true
                false
            }
            Folders.AUTO -> try {
                synchronized(this) {
                    val key = real.register(service, KINDS, ExtendedWatchEventModifier.FILE_TREE)
                    add(Folder(real, key), group)
                    group.recursive = true
                    groups[real to role] = group
                }
                true
            } catch (e: UnsupportedOperationException) {
                // inotify, which the JDK does not ask for the folders under a folder: each is registered then. Another JDK polls what is registered.
                group.eachFolder = service.javaClass.name == "sun.nio.fs.LinuxWatchService"
                if (!group.eachFolder) logger.info("This Java cannot watch the folders of a tree: the git status of the terminals is read every few seconds instead")
                false
            } catch (e: LinkageError) {
                // A runtime without jdk.unsupported, which has the modifier: a bundle whose runtime was made without it.
                logger.warn("This Java has no ExtendedWatchEventModifier (jdk.unsupported): the git status of the terminals is read every few seconds instead", e)
                false
            } catch (e: IOException) {
                logger.debug("Cannot watch {}", real, e)
                return null
            }
        }
        if (inOne) return group
        if (!group.eachFolder) {
            synchronized(this) {
                if (register(service, real, group) != Registered.YES) return null
                groups[real to role] = group
            }
            return group
        }
        synchronized(this) {
            // Until it has too many folders.
            group.recursive = true
            groups[real to role] = group
        }
        reconcile(group, first = true)
        val rootWatched = synchronized(this) { real in group.folders }
        if (!rootWatched) {
            synchronized(this) { stop(group, onChange) }
            return null
        }
        return group
    }

    private enum class Registered { YES, NO, LIMIT }

    // Registers [path] for [group], or shares the registration that it has. Under the monitor.
    private fun register(service: WatchService, path: Path, group: Group): Registered {
        byPath[path]?.takeIf { it.key.isValid }?.let {
            add(it, group)
            return Registered.YES
        }
        val key = try {
            path.register(service, *KINDS)
        } catch (e: IOException) {
            // What the JDK says when inotify refuses a watch for its limit (ENOSPC).
            if (e.message?.contains("inotify watches") == true) return Registered.LIMIT
            logger.debug("Cannot watch {}", path, e)
            return Registered.NO
        }
        // A folder that was moved keeps its inotify watch, and so its key: it is the folder at its new path now.
        byKey[key]?.let { forget(it) }
        add(Folder(path, key), group)
        return Registered.YES
    }

    // Under the monitor.
    private fun add(folder: Folder, group: Group) {
        byPath[folder.path] = folder
        byKey[folder.key] = folder
        folder.owners += group
        group.folders.add(folder.path)
    }

    // [group] no longer wants [path]: the registration goes when nobody does. Under the monitor.
    private fun release(group: Group, path: Path) {
        group.folders.remove(path)
        val folder = byPath[path] ?: return
        folder.owners.remove(group)
        if (folder.owners.isEmpty()) {
            folder.key.cancel()
            forget(folder)
        }
    }

    // A folder whose key is no more (cancelled, or the folder deleted). Under the monitor.
    private fun forget(folder: Folder) {
        if (byPath[folder.path] === folder) byPath.remove(folder.path)
        if (byKey[folder.key] === folder) byKey.remove(folder.key)
        folder.owners.forEach { it.folders.remove(folder.path) }
        folder.owners.clear()
    }

    // Under the monitor.
    private fun stop(group: Group, onChange: () -> Unit) {
        group.listeners.remove(onChange)
        if (group.listeners.isEmpty() && groups[group.directory to group.role] === group) drop(group)
    }

    // Under the monitor.
    private fun drop(group: Group) {
        if (groups[group.directory to group.role] === group) groups.remove(group.directory to group.role)
        group.folders.toList().forEach { release(group, it) }
    }

    // Looks for the folders of [group] again, after [delayMs] and not sooner than [RECONCILE_INTERVAL_MS] after the last look (it walks the tree and runs
    // git): what happens meanwhile is one look.
    private fun schedule(group: Group, delayMs: Long = RECONCILE_DELAY_MS) {
        val (reconciler, waitMs) = synchronized(this) {
            if (group.pending || closed) return
            group.pending = true
            val sinceMs = (System.nanoTime() - group.lastReconcile) / 1_000_000
            val reconciler = reconciler
                ?: Executors.newSingleThreadScheduledExecutor { Thread(it, "katty-git-folders").apply { isDaemon = true } }.also { reconciler = it }
            reconciler to maxOf(delayMs, RECONCILE_INTERVAL_MS - sinceMs)
        }
        try {
            reconciler.schedule({
                synchronized(this) { group.pending = false }
                reconcile(group, first = false)
            }, waitMs, TimeUnit.MILLISECONDS)
        } catch (e: RejectedExecutionException) {
            // Closed meanwhile.
        }
    }

    /**
     * Registers the folders of [group] that it should have and lets go of the others. What is made in a folder before it is registered is not told:
     * the group is told when a folder was added, so that it is read again, and when it stops or starts having all its folders, so that its reader
     * knows whether to poll.
     */
    private fun reconcile(group: Group, first: Boolean) {
        var retry = false
        val told = registering.withLock {
            val service = synchronized(this) {
                if (closed || groups[group.directory to group.role] !== group) return
                group.lastReconcile = System.nanoTime()
                service
            } ?: return
            val wanted = wantedFolders(group)
            val few = fewFolders(group)
            synchronized(this) {
                if (closed || groups[group.directory to group.role] !== group) return
                val wasRecursive = group.recursive
                var added = 0
                when (wanted) {
                    is Wanted.Some -> {
                        val registered = register(service, group, wanted.folders)
                        if (registered == null) {
                            reduce(group)
                            added = register(service, group, few) ?: 0
                        } else {
                            added = registered
                            if (group.unknown) {
                                group.unknown = false
                                group.recursive = !group.reduced
                            }
                        }
                    }
                    Wanted.TooMany -> {
                        reduce(group)
                        added = register(service, group, few) ?: 0
                    }
                    Wanted.Unknown -> {
                        if (!group.unknown) {
                            group.unknown = true
                            logger.info("Git cannot say which folders of {} it ignores: its git status is read every few seconds until it can", group.directory)
                        }
                        group.recursive = false
                        added = register(service, group, few) ?: 0
                        retry = true
                    }
                }
                !first && (added > 0 || wasRecursive != group.recursive)
            }
        }
        if (retry) schedule(group, UNKNOWN_RETRY_MS)
        if (told) tell(group)
    }

    // Registers [wanted] for [group] and lets go of the rest: how many were added, `null` when the budget or inotify's limit was reached. Under the monitor.
    private fun register(service: WatchService, group: Group, wanted: Set<Path>): Int? {
        (group.folders - wanted).forEach { release(group, it) }
        val missing = wanted - group.folders
        if (!group.reduced && byKey.size + missing.size > budget) return null
        var added = 0
        for (path in missing) {
            when (register(service, path, group)) {
                Registered.YES -> added++
                Registered.NO -> Unit
                Registered.LIMIT -> return null
            }
        }
        return added
    }

    // Under the monitor.
    private fun reduce(group: Group) {
        if (group.reduced) return
        group.reduced = true
        group.recursive = false
        logger.info(
            "{} has too many folders to watch each ({} for all the trees at most): its git status is read every few seconds instead",
            group.directory, budget,
        )
    }

    /** The folders that [group] should have registered: every folder of the tree that git does not ignore, its git directory, and their refs. */
    private fun wantedFolders(group: Group): Wanted {
        if (group.reduced) return Wanted.Some(fewFolders(group))
        val wanted = LinkedHashSet<Path>()
        if (group.role == Role.REFS) return walk(group.directory, wanted, null)
        val ignored = HashSet<Path>()
        ignoredFolders(group.directory)?.let(ignored::addAll) ?: return Wanted.Unknown
        return walk(group.directory, wanted, ignored)
    }

    // What a tree whose folders are not all watched has: its root, and its git directory with its refs and its info (`exclude`).
    private fun fewFolders(group: Group): Set<Path> {
        val few = LinkedHashSet<Path>()
        few.add(group.directory)
        if (group.role == Role.TREE) {
            val gitDir = group.directory.resolve(".git")
            if (Files.isDirectory(gitDir, NOFOLLOW_LINKS)) gitFolders(gitDir, few)
        }
        return few
    }

    // A git directory, its info and its refs, not its objects nor its logs.
    private fun gitFolders(gitDir: Path, into: MutableSet<Path>) {
        into.add(gitDir)
        gitDir.resolve("info").takeIf { Files.isDirectory(it, NOFOLLOW_LINKS) }?.let(into::add)
        walk(gitDir.resolve("refs"), into, null)
    }

    // Adds the folders under [start] to [into], not the [ignored] ones (to which the ones of a repository inside it are added: `null` for a walk that
    // ignores none), and of a git directory only itself, its info and its refs.
    private fun walk(start: Path, into: MutableSet<Path>, ignored: MutableSet<Path>?): Wanted {
        if (!Files.isDirectory(start, NOFOLLOW_LINKS)) return Wanted.Some(into)
        var outcome: Wanted? = null
        try {
            Files.walkFileTree(start, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (ignored != null && dir in ignored) return FileVisitResult.SKIP_SUBTREE
                    if (dir != start && dir.fileName?.toString() == ".git") {
                        gitFolders(dir, into)
                    } else {
                        into.add(dir)
                        // A repository inside the tree (a submodule) has its own ignored folders.
                        if (ignored != null && dir != start && Files.exists(dir.resolve(".git"), NOFOLLOW_LINKS)) {
                            ignoredFolders(dir)?.let(ignored::addAll) ?: run { outcome = Wanted.Unknown }
                        }
                    }
                    if (outcome == null && into.size > budget) outcome = Wanted.TooMany
                    return when {
                        outcome != null -> FileVisitResult.TERMINATE
                        dir != start && dir.fileName?.toString() == ".git" -> FileVisitResult.SKIP_SUBTREE
                        else -> FileVisitResult.CONTINUE
                    }
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes) = FileVisitResult.CONTINUE

                override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE
            })
        } catch (e: IOException) {
            logger.debug("Cannot walk {}", start, e)
        }
        return outcome ?: Wanted.Some(into)
    }

    // Under the monitor.
    private fun start(): WatchService? {
        val made = try {
            FileSystems.getDefault().newWatchService()
        } catch (e: IOException) {
            logger.warn("Cannot watch the repositories: what changes while a program runs is not seen", e)
            return null
        }
        service = made
        thread(name = "katty-git-trees", isDaemon = true) { run(made) }
        return made
    }

    private fun run(service: WatchService) {
        while (true) {
            val key = try {
                service.take()
            } catch (e: ClosedWatchServiceException) {
                return
            } catch (e: InterruptedException) {
                return
            }
            val events = key.pollEvents()
            val valid = key.reset()
            val (folder, owners) = synchronized(this) {
                val folder = byKey[key]
                val owners = folder?.owners?.toList().orEmpty()
                // Cancelled, or the folder is gone: its group looks for its folders again.
                if (!valid && folder != null) forget(folder)
                folder to owners
            }
            folder ?: continue
            for (group in owners) {
                var told = !valid && group.eachFolder
                var again = !valid && group.eachFolder
                for (event in events) {
                    val kind = event.kind()
                    val context = event.context() as? Path
                    if (kind == OVERFLOW || context == null) {
                        told = true
                        again = again || group.eachFolder
                        continue
                    }
                    val path = folder.path.resolve(context)
                    if (group.eachFolder && (isFolderChange(group, kind, path) || isIgnoreFile(path))) again = true
                    if (!told && isRelevant(group, kind, path)) told = true
                }
                if (again) schedule(group)
                if (told) tell(group)
            }
        }
    }

    // What says which files git ignores: a `.gitignore`, or the `exclude` of a git directory.
    private fun isIgnoreFile(path: Path): Boolean {
        val name = path.fileName?.toString()
        return name == ".gitignore" || name == "exclude" && path.parent?.fileName?.toString() == "info"
    }

    // A folder that appears, or one of the group's that goes (deleted or moved).
    private fun isFolderChange(group: Group, kind: WatchEvent.Kind<*>, path: Path): Boolean = when (kind) {
        ENTRY_CREATE -> Files.isDirectory(path, NOFOLLOW_LINKS)
        ENTRY_DELETE -> synchronized(this) { path in group.folders }
        else -> false
    }

    private fun tell(group: Group) {
        val listeners = synchronized(this) { group.listeners.toList() }
        for (listener in listeners) {
            try {
                listener()
            } catch (e: Exception) {
                logger.error("A listener of {} failed", group.directory, e)
            }
        }
    }

    override fun close() {
        synchronized(this) {
            closed = true
            groups.clear()
            byPath.clear()
            byKey.clear()
            try {
                service?.close()
            } catch (e: IOException) {
                logger.debug("Closing the watch service failed", e)
            }
            reconciler?.shutdownNow()
        }
    }

    internal companion object {
        private val KINDS = arrayOf<WatchEvent.Kind<*>>(ENTRY_CREATE, ENTRY_MODIFY, ENTRY_DELETE)

        // How long the folders of a tree wait to be looked for again after one changed (a checkout makes many at once), the least time between two
        // looks, and when to ask git again which folders it ignores after it could not say: as often as the tree is read meanwhile, since the first
        // git of a machine may fail once (seen on CI's macOS, the reason not known).
        private const val RECONCILE_DELAY_MS = 150L
        private const val RECONCILE_INTERVAL_MS = 1_000L
        private const val UNKNOWN_RETRY_MS = 5_000L

        // What git keeps in a git directory that says what the status is. `FETCH_HEAD` and `packed-refs` move the upstream, which is how far the
        // branch is ahead or behind, `info` has the `exclude` of the repository; the others say what git is in the middle of.
        private val GIT_DIR_FILES = setOf(
            "HEAD", "index", "refs", "packed-refs", "FETCH_HEAD", "info",
            "MERGE_HEAD", "REBASE_HEAD", "CHERRY_PICK_HEAD", "REVERT_HEAD", "BISECT_LOG", "rebase-merge", "rebase-apply",
        )

        /**
         * How many folders the trees may take of the user's inotify watches: half of them (`max_user_watches`), since the IDEs and the other
         * watchers take theirs from the same.
         */
        fun defaultBudget(): Int = try {
            // A line: a file of /proc says it has no size, and Files.readString read only its first character (measured).
            Files.newBufferedReader(Path.of("/proc/sys/fs/inotify/max_user_watches")).use { it.readLine() }.trim().toInt() / 2
        } catch (e: Exception) {
            DEFAULT_BUDGET
        }

        private const val DEFAULT_BUDGET = 4_096

        /**
         * Whether an event of [path] (a path under [Group.directory]) may change the status: a file of the tree, or one of [GIT_DIR_FILES] of a git
         * directory, but no lock. What git-status-watch's `is_relevant` does.
         */
        private fun isRelevant(group: Group, kind: WatchEvent.Kind<*>, path: Path): Boolean {
            val relative = if (path.startsWith(group.directory)) group.directory.relativize(path) else return true
            if (relative.nameCount == 0 || relative.toString().isEmpty()) return true
            if (relative.fileName?.toString()?.endsWith(".lock") == true) return false
            // Windows tells a folder whose entries changed as modified (`.git` when an object is written in `.git/objects`: measured), which says
            // nothing of its own: what changed in it is told for itself, when the folders of the tree are watched.
            if (kind == ENTRY_MODIFY && group.recursive && Files.isDirectory(path)) return false
            return when (group.role) {
                Role.TREE -> relative.getName(0).toString() != ".git" || relative.nameCount == 1 || relative.getName(1).toString() in GIT_DIR_FILES
                Role.GIT_DIR, Role.COMMON_DIR -> relative.getName(0).toString() in GIT_DIR_FILES
                Role.REFS -> true
            }
        }
    }
}
