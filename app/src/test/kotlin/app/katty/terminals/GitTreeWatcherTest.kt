package app.katty.terminals

import app.katty.core.GitReader
import app.katty.core.GitTree
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// The tests run on the JetBrains Runtime of the toolchain, whose watch service watches a whole tree on macOS and Windows, and each folder on
// Linux. [GitTreeWatcherEachFolderTest] runs them folder by folder everywhere.
open class GitTreeWatcherTest {
    protected val root: Path = Files.createTempDirectory("katty-trees").toRealPath()
    internal open val watcher = GitTreeWatcher()

    @AfterTest
    fun cleanUp() {
        watcher.close()
        root.toFile().deleteRecursively()
    }

    protected fun git(directory: Path, vararg arguments: String) {
        val process = ProcessBuilder(listOf("git", "-c", "user.name=t", "-c", "user.email=t@t", "-c", "commit.gpgsign=false", "-c", "init.defaultBranch=main") + arguments)
            .directory(directory.toFile()).redirectErrorStream(true).start()
        val output = process.inputStream.readBytes().decodeToString()
        check(process.waitFor() == 0) { "git ${arguments.joinToString(" ")} failed: $output" }
    }

    protected fun repository(): Path {
        val repo = root.resolve("repo").createDirectories()
        git(repo, "init", "-q")
        repo.resolve("src/main/deep").createDirectories().resolve("a.txt").writeText("a")
        git(repo, "add", ".")
        git(repo, "commit", "-qm", "first")
        return repo
    }

    protected fun tree(directory: Path): GitTree = GitReader.locate(directory)!!

    protected fun awaitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(20)
        assertTrue(condition(), what)
    }

    // Told only after a moment: the service tells within a few hundred milliseconds, and what is tested is that nothing is told.
    protected fun assertNothingTold(told: AtomicInteger, what: String) {
        Thread.sleep(1_000)
        assertEquals(0, told.get(), what)
    }

    // Waits for the service to have nothing more to tell of what was done before, and counts from there.
    protected fun settled(told: AtomicInteger) {
        var last: Int
        do {
            last = told.get()
            Thread.sleep(700)
        } while (told.get() != last)
        told.set(0)
    }

    @Test
    fun anEditDeepInTheTreeIsTold() {
        val repo = repository()
        val told = AtomicInteger()
        val watching = assertNotNull(watcher.watch(tree(repo)) { told.incrementAndGet() })
        assertTrue(watching.recursive)

        repo.resolve("src/main/deep/a.txt").writeText("changed")

        awaitUntil("an edit four folders down is told") { told.get() > 0 }
    }

    @Test
    fun whatGitDoesIsToldAndWhatSaysNothingOfTheStatusIsNot() {
        val repo = repository()
        val told = AtomicInteger()
        watcher.watch(tree(repo)) { told.incrementAndGet() }!!
        settled(told)

        // Git's objects, its logs and its locks say nothing of the status.
        repo.resolve(".git/objects/ab").createDirectories().resolve("cdef").writeText("object")
        repo.resolve(".git/logs/HEAD").writeText("log")
        repo.resolve(".git/index.lock").writeText("lock")
        assertNothingTold(told, "objects, logs and locks are not told")
        Files.delete(repo.resolve(".git/index.lock"))

        repo.resolve("src/main/deep/a.txt").writeText("staged")
        settled(told)
        git(repo, "add", ".")
        awaitUntil("git add writes the index, which is told") { told.get() > 0 }
        settled(told)
        git(repo, "checkout", "-q", "-b", "feature")
        awaitUntil("a checkout writes HEAD, which is told") { told.get() > 0 }
    }

    // A linked working tree's index, HEAD and refs are in the repository's git directory, outside the tree: they are watched too.
    @Test
    fun whatGitDoesInALinkedTreeIsTold() {
        val repo = repository()
        val linked = root.resolve("linked")
        git(repo, "worktree", "add", "-q", "-b", "linked", linked.toString())
        val tree = tree(linked)
        assertTrue(tree.gitDirOutside)
        val told = AtomicInteger()
        watcher.watch(tree) { told.incrementAndGet() }!!

        linked.resolve("src/main/deep/a.txt").writeText("changed")
        awaitUntil("an edit in the linked tree is told") { told.get() > 0 }
        settled(told)

        // Not a file of the tree: only the index in .git/worktrees/linked changes.
        git(linked, "add", ".")
        awaitUntil("git add in the linked tree is told") { told.get() > 0 }
        settled(told)

        // The branch of the linked tree moves in the refs that the trees share.
        git(linked, "commit", "-qm", "linked")
        awaitUntil("a commit in the linked tree is told") { told.get() > 0 }
    }

    @Test
    fun everyoneWhoWatchesATreeIsToldUntilTheyStop() {
        val repo = repository()
        val first = AtomicInteger()
        val second = AtomicInteger()
        val firstWatch = watcher.watch(tree(repo)) { first.incrementAndGet() }!!
        watcher.watch(tree(repo.resolve("src"))) { second.incrementAndGet() }!!

        repo.resolve("b.txt").writeText("b")
        awaitUntil("both are told") { first.get() > 0 && second.get() > 0 }

        firstWatch.close()
        settled(first)
        settled(second)
        repo.resolve("c.txt").writeText("c")
        awaitUntil("the other is told again") { second.get() > 0 }
        assertEquals(0, first.get(), "The one that stopped is not told any more")
    }

    // What another JDK does: the tree's folders are not watched, which the reader is told, to read it every few seconds instead.
    @Test
    fun withoutTheFoldersOfATreeTheWatchSaysSo() {
        val flat = GitTreeWatcher(GitTreeWatcher.Folders.ROOT)
        try {
            val repo = repository()
            val watching = assertNotNull(flat.watch(tree(repo)) {})
            assertFalse(watching.recursive)
        } finally {
            flat.close()
        }
    }

    @Test
    fun aTreeThatIsGoneCannotBeWatched() {
        val repo = repository()
        val tree = tree(repo)
        repo.toFile().deleteRecursively()

        assertNull(watcher.watch(tree) {})
    }
}

// Folder by folder, as on Linux, whatever the system: what git ignores is not watched.
class GitTreeWatcherEachFolderTest : GitTreeWatcherTest() {
    override val watcher = GitTreeWatcher(GitTreeWatcher.Folders.EACH)

    private fun registered(path: Path) = path in watcher.registeredFolders()

    private fun ignoringBuild(repo: Path) {
        repo.resolve(".gitignore").writeText("build/\n")
        git(repo, "add", ".gitignore")
        git(repo, "commit", "-qm", "ignore")
    }

    @Test
    fun theFoldersThatGitIgnoresAreNotWatched() {
        val repo = repository()
        ignoringBuild(repo)
        repo.resolve("build/classes/main").createDirectories().resolve("A.class").writeText("a")
        repo.resolve(".git/objects/ab").createDirectories()

        watcher.watch(tree(repo)) {}!!

        // Git may fail to say what it ignores the first time it runs on a machine: it is asked again.
        val watched = listOf(repo, repo.resolve("src/main/deep"), repo.resolve(".git"), repo.resolve(".git/refs/heads"))
        awaitUntil("the folders that git does not ignore are watched") { watcher.registeredFolders().containsAll(watched) }
        val folders = watcher.registeredFolders()
        for (folder in listOf(repo.resolve("build"), repo.resolve("build/classes"), repo.resolve(".git/objects"), repo.resolve(".git/objects/ab"))) {
            assertFalse(folder in folders, "$folder is not watched")
        }
    }

    @Test
    fun aFolderThatAppearsIsWatchedUnlessGitIgnoresIt() {
        val repo = repository()
        ignoringBuild(repo)
        val told = AtomicInteger()
        watcher.watch(tree(repo)) { told.incrementAndGet() }!!

        repo.resolve("build/classes/main").createDirectories()
        repo.resolve("new/a/b").createDirectories().resolve("f.txt").writeText("f")
        awaitUntil("the folders that appear are watched") { registered(repo.resolve("new/a/b")) }
        settled(told)
        assertFalse(watcher.registeredFolders().any { it.startsWith(repo.resolve("build")) }, "An ignored folder that appears is not watched")

        repo.resolve("new/a/b/f.txt").writeText("changed")
        awaitUntil("an edit in a folder that appeared is told") { told.get() > 0 }
    }

    @Test
    fun aFolderThatGoesIsLetGo() {
        val repo = repository()
        watcher.watch(tree(repo)) {}!!
        assertTrue(registered(repo.resolve("src/main/deep")))

        repo.resolve("src/main").toFile().deleteRecursively()

        awaitUntil("a deleted folder is not watched any more") { !registered(repo.resolve("src/main")) && !registered(repo.resolve("src/main/deep")) }
    }

    @Test
    fun aFolderThatGitStartsIgnoringIsLetGo() {
        val repo = repository()
        repo.resolve("logs").createDirectories().resolve("a.log").writeText("a")
        watcher.watch(tree(repo)) {}!!
        assertTrue(registered(repo.resolve("logs")))

        repo.resolve(".gitignore").writeText("logs/\n")

        awaitUntil("a folder that the .gitignore names is not watched any more") { !registered(repo.resolve("logs")) }
    }

    @Test
    fun aTreeWithMoreFoldersThanTheBudgetIsReadOnATimerAndItsGitStillTells() {
        val small = GitTreeWatcher(GitTreeWatcher.Folders.EACH, budget = 5)
        try {
            val repo = repository()
            val told = AtomicInteger()
            val watching = assertNotNull(small.watch(tree(repo)) { told.incrementAndGet() })

            assertFalse(watching.recursive, "Its folders are not all watched")
            assertFalse(repo.resolve("src/main/deep") in small.registeredFolders())
            settled(told)
            repo.resolve("src/main/deep/a.txt").writeText("staged")
            git(repo, "add", ".")
            awaitUntil("git add writes the index, which is still told") { told.get() > 0 }
        } finally {
            small.close()
        }
    }

    @Test
    fun aTreeThatGrowsPastTheBudgetIsReadOnATimerAndItsGitStillTells() {
        val repo = repository()
        val counted = GitTreeWatcher(GitTreeWatcher.Folders.EACH)
        val folders = try {
            counted.watch(tree(repo)) {}!!
            counted.registeredFolders().size
        } finally {
            counted.close()
        }
        val small = GitTreeWatcher(GitTreeWatcher.Folders.EACH, budget = folders + 2)
        try {
            val told = AtomicInteger()
            val watching = assertNotNull(small.watch(tree(repo)) { told.incrementAndGet() })
            assertTrue(watching.recursive)

            repo.resolve("a/b/c/d/e").createDirectories()

            awaitUntil("a tree with more folders than the budget is not watched whole any more") { !watching.recursive }
            awaitUntil("its folders are let go") { repo.resolve("src/main/deep") !in small.registeredFolders() }
            settled(told)
            repo.resolve("src/main/deep/a.txt").writeText("staged")
            git(repo, "add", ".")
            awaitUntil("git add writes the index, which is still told") { told.get() > 0 }
        } finally {
            small.close()
        }
    }

    @Test
    fun withoutWhatGitIgnoresOnlyTheGitDirectoryIsWatched() {
        val blind = GitTreeWatcher(GitTreeWatcher.Folders.EACH, ignoredFolders = { null })
        try {
            val repo = repository()
            val told = AtomicInteger()
            val watching = assertNotNull(blind.watch(tree(repo)) { told.incrementAndGet() })

            assertFalse(watching.recursive, "Read on a timer")
            assertFalse(repo.resolve("src/main/deep") in blind.registeredFolders(), "Not every folder, which may be build/ or node_modules/")
            assertTrue(repo.resolve(".git") in blind.registeredFolders())
            settled(told)
            repo.resolve("src/main/deep/a.txt").writeText("staged")
            git(repo, "add", ".")
            awaitUntil("git add writes the index, which is still told") { told.get() > 0 }
        } finally {
            blind.close()
        }
    }

    @Test
    fun aFolderThatTheExcludeOfTheRepositoryNamesIsLetGo() {
        val repo = repository()
        repo.resolve("logs").createDirectories().resolve("a.log").writeText("a")
        val told = AtomicInteger()
        watcher.watch(tree(repo)) { told.incrementAndGet() }!!
        assertTrue(registered(repo.resolve("logs")))
        settled(told)

        repo.resolve(".git/info").createDirectories().resolve("exclude").writeText("logs/\n")

        awaitUntil("the exclude of the repository changes the status, which is told") { told.get() > 0 }
        awaitUntil("a folder that it names is not watched any more") { !registered(repo.resolve("logs")) }
    }

    @Test
    fun theBudgetIsHalfOfTheWatchesOfTheUser() {
        val limit = Path.of("/proc/sys/fs/inotify/max_user_watches")
        org.junit.Assume.assumeTrue("Linux's inotify", Files.exists(limit))

        assertEquals(Files.readAllLines(limit).single().trim().toInt() / 2, GitTreeWatcher.defaultBudget())
    }

    // The refs of the repository are a folder of its tree and the refs of its linked trees: one registration, which outlives one of them.
    @Test
    fun twoTreesThatShareTheirRefsKeepThemWhenOneStops() {
        val repo = repository()
        val linked = root.resolve("linked")
        git(repo, "worktree", "add", "-q", "-b", "linked", linked.toString())
        val main = watcher.watch(tree(repo)) {}!!
        val told = AtomicInteger()
        watcher.watch(tree(linked)) { told.incrementAndGet() }!!

        main.close()
        assertTrue(registered(repo.resolve(".git/refs/heads")), "The linked tree still has the refs")
        assertFalse(registered(repo.resolve("src/main/deep")), "The folders of the tree that stopped are let go")
        settled(told)
        linked.resolve("b.txt").writeText("b")
        git(linked, "add", ".")
        git(linked, "commit", "-qm", "linked")
        awaitUntil("a commit in the linked tree is told") { told.get() > 0 }
    }
}
