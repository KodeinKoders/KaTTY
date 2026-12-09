package app.katty.update

import app.katty.BuildConfig
import app.katty.core.AppVersion
import app.katty.core.parseDesktopEntry
import app.katty.core.parseExec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
import kotlin.io.path.isExecutable
import kotlin.io.path.isSymbolicLink
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinuxInstallTest {
    private val root = createTempDirectory("katty-install").toRealPath()
    private val data = root.resolve("share")
    private val places = LinuxPlaces.of(mapOf("XDG_DATA_HOME" to data.toString()), root)

    @AfterTest
    fun clean() = deleteTree(root)

    // A copy as jpackage makes it: an executable launcher, the configuration that has the version, and a link as the runtime's legal notices have.
    private fun copy(at: Path, version: String): LinuxCopy {
        Files.createDirectories(at.resolve("bin"))
        Files.createDirectories(at.resolve("lib/app"))
        Files.createDirectories(at.resolve("lib/runtime/legal/java.desktop"))
        at.resolve("bin/KaTTY").writeText("#!/bin/sh\necho $version\n")
        Files.setPosixFilePermissions(at.resolve("bin/KaTTY"), PosixFilePermissions.fromString("rwxr-xr-x"))
        at.resolve("lib/app/KaTTY.cfg").writeText("[Application]\napp.mainclass=app.katty.MainKt\n\n[JavaOptions]\njava-options=-Djpackage.app-version=$version\n")
        at.resolve("lib/KaTTY.png").writeText("png")
        at.resolve("lib/runtime/LICENSE").writeText("license")
        Files.createSymbolicLink(at.resolve("lib/runtime/legal/java.desktop/LICENSE"), Path.of("../../LICENSE"))
        return linuxCopyOf(at)!!
    }

    @Test
    fun theVersionOfACopyIsTheOneThatJpackageGivesItsLauncher() {
        assertEquals(AppVersion.parse("1.1.417"), copy(root.resolve("KaTTY-1.1.417"), "1.1.417").version)
        assertNull(linuxCopyOf(root), "a folder that has no launcher is no copy")
        val launcher = root.resolve("KaTTY-1.1.417/bin/KaTTY")
        assertEquals(root.resolve("KaTTY-1.1.417"), runningLinuxCopy(launcher.toString())?.folder)
        assertNull(runningLinuxCopy(null), "Gradle gives no launcher")
    }

    @Test
    fun aCopyThatRunsElsewhereAsksToBeInstalledUnlessTheInstalledOneIsAsRecent() {
        val running = copy(root.resolve("KaTTY-1.1.420"), "1.1.420")
        assertIs<LinuxInstallPlace.None>(linuxInstallPlace(null, places))
        val alone = linuxInstallPlace(running, places)
        assertIs<LinuxInstallPlace.NotInstalled>(alone)
        assertTrue(asksToInstallAtLaunch(alone))

        copy(places.app, "1.1.400")
        val older = linuxInstallPlace(running, places)
        assertIs<LinuxInstallPlace.NotInstalled>(older)
        assertEquals(AppVersion.parse("1.1.400"), older.installed?.version)
        assertTrue(asksToInstallAtLaunch(older), "a newer copy offers to replace the installed one")
        assertFalse(asksToInstallAtLaunch(linuxInstallPlace(copy(root.resolve("KaTTY-1.1.390"), "1.1.390"), places)), "an older one does not")
        assertFalse(asksToInstallAtLaunch(linuxInstallPlace(copy(root.resolve("KaTTY-1.1.400"), "1.1.400"), places)), "nor the same version")

        assertIs<LinuxInstallPlace.Installed>(linuxInstallPlace(linuxCopyOf(places.app), places))
        assertFalse(asksToInstallAtLaunch(linuxInstallPlace(linuxCopyOf(places.app), places)))
    }

    @Test
    fun installingCopiesTheFolderWithItsPermissionsAndLinksAndWritesTheMenuEntry() {
        val running = copy(root.resolve("KaTTY-1.1.420"), "1.1.420")
        val installed = installLinuxCopy(running, places) { false }
        assertEquals(places.app, installed.folder)
        assertTrue(places.app.resolve("bin/KaTTY").isExecutable(), "the launcher stays executable")
        assertTrue(places.app.resolve("lib/runtime/legal/java.desktop/LICENSE").isSymbolicLink(), "a link stays a link")
        assertEquals("license", places.app.resolve("lib/runtime/legal/java.desktop/LICENSE").readText())
        assertTrue(running.folder.resolve("bin/KaTTY").exists(), "the copy that runs is left as it is")
        val entry = parseDesktopEntry("katty", places.desktopEntry.readText())!!
        assertEquals(listOf(places.app.resolve("bin/KaTTY").toString()), parseExec(entry.exec!!))
        assertTrue(desktopEntryLaunches(places.desktopEntry, places.app))
        assertFalse(root.resolve("share/.KaTTY-app.install").exists(), "nothing is left beside it")
    }

    @Test
    fun replacingPutsTheNewCopyInPlaceAndTakesTheOldOneAway() {
        copy(places.app, "1.1.400")
        places.app.resolve("lib/app/old.jar").writeText("old")
        installLinuxCopy(copy(root.resolve("KaTTY-1.1.420"), "1.1.420"), places) { false }
        assertEquals(AppVersion.parse("1.1.420"), linuxCopyOf(places.app)?.version)
        assertFalse(places.app.resolve("lib/app/old.jar").exists(), "nothing of the old copy is mixed with the new one")
        assertFalse(data.resolve(".KaTTY-app.old").exists())
    }

    @Test
    fun aCopyIsNotReplacedWhileAKattyRunsFromItNorWhatIsNotACopy() {
        copy(places.app, "1.1.400")
        val running = copy(root.resolve("KaTTY-1.1.420"), "1.1.420")
        val refused = assertFailsWith<LinuxInstallRefused> { installLinuxCopy(running, places) { folder -> folder == places.app } }
        assertTrue(refused.message!!.startsWith("A KaTTY runs from"), refused.message)
        assertEquals(AppVersion.parse("1.1.400"), linuxCopyOf(places.app)?.version)
        assertFalse(places.desktopEntry.exists())

        deleteTree(places.app)
        Files.createDirectories(places.app)
        places.app.resolve("notes.txt").writeText("mine")
        assertFailsWith<LinuxInstallRefused> { installLinuxCopy(running, places) { false } }
        assertEquals("mine", places.app.resolve("notes.txt").readText(), "what the user keeps there is not deleted")
    }

    @Test
    fun theMenuEntryGivesTheLauncherBackWhateverItsPathHasAndNamesTheClassOfTheWindows() {
        val folder = root.resolve("a \"strange\" \$HOME %u `x` \\ folder")
        val written = LinuxCopy(folder, null)
        val text = desktopEntryText(written)
        val entry = parseDesktopEntry("katty", text)!!
        assertEquals(listOf(folder.resolve("bin/KaTTY").toString()), parseExec(entry.exec!!), text)
        assertEquals(folder.resolve("bin/KaTTY").toString(), entry.tryExec)
        val lines = text.lines()
        // As the specification writes it: in double quotes with `"`, `` ` ``, `$` and `\` escaped and `%` doubled, then the backslashes doubled
        // again for the file (a reader that is not this one, GLib's, does not forgive what this one would).
        val quoted = "\"" + folder.resolve("bin/KaTTY").toString()
            .replace("\\", "\\\\").replace("\"", "\\\"").replace("`", "\\`").replace("$", "\\$").replace("%", "%%") + "\""
        assertTrue("Exec=${quoted.replace("\\", "\\\\")}" in lines, text)
        assertTrue("Icon=${folder.resolve("lib/KaTTY.png").toString().replace("\\", "\\\\")}" in lines, text)
        // The class that the windows have (measured with xprop: AWT names it after the main class), which the dock matches the entry with.
        assertTrue("StartupWMClass=app-katty-MainKt" in lines, text)
    }

    @Test
    fun theClassOfTheWindowsFollowsTheMainClassOfTheBuild() {
        assertEquals("app-katty-MainKt", windowClass(BuildConfig.MAIN_CLASS))
        // The build's main class is one that has a main: renaming it changes the class of the windows, and the entry with it.
        Class.forName(BuildConfig.MAIN_CLASS).getMethod("main", Array<String>::class.java)
    }

    @Test
    fun anEntryThatStartsAnotherProgramIsNotKattys() {
        Files.createDirectories(places.desktopEntry.parent)
        places.desktopEntry.writeText("[Desktop Entry]\nType=Application\nName=Mine\nExec=/usr/bin/mine %U\n")
        assertFalse(desktopEntryLaunches(places.desktopEntry, places.app))
        assertFalse(desktopEntryLaunches(data.resolve("missing.desktop"), places.app))
    }

    @Test
    fun theProcessesOfAFolderAreTheOnesWhoseExecutableIsInIt() {
        val proc = root.resolve("proc")
        val launcher = copy(places.app, "1.1.400").launcher
        fun process(pid: Long, executable: String) {
            Files.createDirectories(proc.resolve("$pid"))
            Files.createSymbolicLink(proc.resolve("$pid/exe"), Path.of(executable))
        }
        process(10, launcher.toString())
        process(11, "/usr/bin/bash")
        process(12, "$launcher (deleted)")
        process(13, launcher.toString())
        Files.createDirectories(proc.resolve("self"))
        Files.createDirectories(proc.resolve("14"))
        assertEquals(listOf(10L, 12L), processesRunningFrom(places.app, proc, self = 13).sorted())
        assertEquals(emptyList(), processesRunningFrom(places.app, root.resolve("nothing"), self = 13))
    }

    @Test
    fun theFinisherOpensTheInstalledCopyOnceKattyHasExited() {
        val marker = root.resolve("opened")
        val launcher = root.resolve("launcher")
        launcher.writeText("#!/bin/sh\necho opened > '$marker'\n")
        Files.setPosixFilePermissions(launcher, PosixFilePermissions.fromString("rwxr-xr-x"))
        val katty = ProcessBuilder("sleep", "1").start()
        val log = root.resolve("updates/install.log")
        val finisher = startLinuxFinisher(katty.pid(), LinuxExitStep.Open(launcher), log)
        Thread.sleep(300)
        assertFalse(marker.exists(), "nothing is opened while KaTTY runs")
        assertTrue(finisher.waitFor(10, TimeUnit.SECONDS), log.readText())
        assertEquals("opened", marker.readText().trim())
    }

    @Test
    fun theFinisherRemovesTheInstallationOnceKattyHasExited() {
        copy(places.app, "1.1.400")
        writeDesktopEntry(places.desktopEntry, linuxCopyOf(places.app)!!)
        val katty = ProcessBuilder("sleep", "0.5").start()
        val finisher = startLinuxFinisher(katty.pid(), LinuxExitStep.Remove(places.app, places.desktopEntry), root.resolve("install.log"))
        assertTrue(finisher.waitFor(10, TimeUnit.SECONDS))
        assertFalse(places.app.exists())
        assertFalse(places.desktopEntry.exists())
        assertTrue(data.exists(), "the data folder stays")
    }

    @Test
    fun theFinisherDoesNothingWhenKattyStillRunsAfterItsWait() {
        copy(places.app, "1.1.400")
        val katty = ProcessBuilder("sleep", "30").start()
        try {
            val log = root.resolve("install.log")
            val finisher = startLinuxFinisher(katty.pid(), LinuxExitStep.Remove(places.app, null), log, waitSeconds = 1)
            assertTrue(finisher.waitFor(10, TimeUnit.SECONDS))
            assertEquals(1, finisher.exitValue())
            assertTrue(places.app.exists(), "a copy that runs is not removed")
            assertTrue(log.readText().contains("still runs after 1 s"), log.readText())
        } finally {
            katty.destroyForcibly()
        }
    }

    @Test
    fun theInstallerInstallsThenQuitsAndOpensTheInstalledCopyAtExit() = runBlocking {
        val running = copy(root.resolve("KaTTY-1.1.420"), "1.1.420")
        val steps = mutableListOf<LinuxExitStep>()
        var quits = false
        val asked = CompletableDeferred<Unit>()
        val installer = LinuxInstaller(
            places, running, CoroutineScope(Dispatchers.IO), root.resolve("install.log"), data.resolve("KaTTY"),
            requestQuit = { answer -> answer(quits); asked.complete(Unit) },
            install = { copy, at -> installLinuxCopy(copy, at) { false } },
            finish = { _, step, _ -> steps += step },
        )
        installer.install()
        withTimeout(10_000) { asked.await() }
        assertTrue(installer.status.value.installed)
        // The user did not quit: nothing is opened at the next quit.
        installer.finishAtExit()
        assertEquals(emptyList(), steps)

        quits = true
        val quit = CompletableDeferred<Unit>()
        val second = LinuxInstaller(
            places, running, CoroutineScope(Dispatchers.IO), root.resolve("install.log"), data.resolve("KaTTY"),
            requestQuit = { answer -> answer(quits); quit.complete(Unit) },
            install = { copy, at -> installLinuxCopy(copy, at) { false } },
            finish = { _, step, _ -> steps += step },
        )
        second.install()
        withTimeout(10_000) { quit.await() }
        second.finishAtExit()
        assertEquals(listOf<LinuxExitStep>(LinuxExitStep.Open(places.app.resolve("bin/KaTTY"))), steps)
    }

    @Test
    fun aFailedInstallationSaysWhy() = runBlocking {
        copy(places.app, "1.1.400")
        val installer = LinuxInstaller(
            places, copy(root.resolve("KaTTY-1.1.420"), "1.1.420"), CoroutineScope(Dispatchers.IO), root.resolve("install.log"), data.resolve("KaTTY"),
            requestQuit = { error("no quit when it failed") },
            install = { copy, at -> installLinuxCopy(copy, at) { true } },
        )
        installer.install()
        val failed = withTimeout(10_000) { installer.status.first { it.failure != null } }
        assertTrue(failed.failure!!.startsWith("A KaTTY runs from"), failed.failure)
        assertFalse(failed.working)
    }

    @Test
    fun uninstallingRemovesTheFolderAndKattysEntryOnlyOnceItHasQuit() {
        val installed = copy(places.app, "1.1.400")
        writeDesktopEntry(places.desktopEntry, installed)
        val steps = mutableListOf<LinuxExitStep>()
        val installer = LinuxInstaller(
            places, linuxCopyOf(places.app.toRealPath()), CoroutineScope(Dispatchers.IO), root.resolve("install.log"), data.resolve("KaTTY"),
            requestQuit = { answer -> answer(true) },
            finish = { _, step, _ -> steps += step },
        )
        assertIs<LinuxInstallPlace.Installed>(installer.status.value.place)
        installer.uninstall()
        assertTrue(places.app.exists(), "nothing is removed while it runs")
        installer.finishAtExit()
        assertEquals(listOf<LinuxExitStep>(LinuxExitStep.Remove(places.app, places.desktopEntry)), steps)

        // An entry that is not KaTTY's stays.
        places.desktopEntry.writeText("[Desktop Entry]\nType=Application\nName=Mine\nExec=/usr/bin/mine\n")
        installer.uninstall()
        installer.finishAtExit()
        assertEquals(LinuxExitStep.Remove(places.app, null), steps.last())
    }

    @Test
    fun uninstallingIsRefusedWhileAnotherKattyRunsFromTheInstalledCopy() {
        copy(places.app, "1.1.400")
        val steps = mutableListOf<LinuxExitStep>()
        var quits = 0
        val installer = LinuxInstaller(
            places, linuxCopyOf(places.app.toRealPath()), CoroutineScope(Dispatchers.IO), root.resolve("install.log"), data.resolve("KaTTY"),
            requestQuit = { answer -> quits++; answer(true) },
            finish = { _, step, _ -> steps += step },
            othersRunFrom = { it == places.app },
        )
        installer.uninstall()
        installer.finishAtExit()
        assertEquals(0, quits, "it does not quit")
        assertEquals(emptyList(), steps)
        assertTrue(installer.status.value.failure!!.startsWith("Another KaTTY runs from"), installer.status.value.failure)
    }

    @Test
    fun theOfferSaysWhatIsInstalledWhere() {
        val running = copy(root.resolve("KaTTY-1.1.420"), "1.1.420")
        val install = installOffer(LinuxInstallPlace.NotInstalled(running, null), places, root)
        assertEquals("Install KaTTY?", install.title)
        assertTrue(install.message.startsWith("This KaTTY runs from ~/KaTTY-1.1.420. Installing it copies it to ~/share/KaTTY-app,"), install.message)
        val replace = installOffer(LinuxInstallPlace.NotInstalled(running, LinuxCopy(places.app, AppVersion.parse("1.1.400"))), places, root)
        assertEquals("Replace the installed KaTTY?", replace.title)
        assertTrue(replace.message.startsWith("KaTTY 1.1.400 is installed in ~/share/KaTTY-app. Replacing it installs KaTTY 1.1.420 there"), replace.message)
        assertEquals("Replace", replace.action)
    }
}
