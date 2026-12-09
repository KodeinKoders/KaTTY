package app.katty.update

import app.katty.core.AppVersion
import app.katty.core.UpdateTarget
import app.katty.core.UpdateUnavailable
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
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

/**
 * The installation of Windows: where it is, what it keeps, takes back and forgets, with a verifier that accepts what says the right version
 * (what runs everywhere), and the finisher with a msiexec of the test and the verifier on a real installer (on Windows only).
 */
class WindowsInstallationTest {
    private val folder = createTempDirectory("katty-windows-installation")
    private val local = folder.resolve("Local")
    private val launcher = local.resolve("KaTTY/KaTTY.exe")
    private val updates = local.resolve("KaTTY-updates")
    private val logs = folder.resolve("support/updates")
    private val finished = mutableListOf<WindowsFinish>()

    private val v11 = AppVersion.parse("1.0.11")!!
    private val v12 = AppVersion.parse("1.0.12")!!

    /** Accepts an installer whose content is its version, and refuses the others. */
    private val verifier = object : MsiVerifier() {
        override fun verify(msi: Path, expected: AppVersion) {
            if (msi.readText() != expected.toString()) throw UpdateRejected("the installer is not signed by Kodein")
        }
    }

    private val installation = WindowsInstallation(
        UpdateTarget.WINDOWS_ARM64,
        WindowsLocation.Installed(local.resolve("KaTTY"), launcher, updates),
        verifier,
        logs,
        finish = { finished += it },
    )

    @AfterTest
    fun clean() {
        deleteRecursively(folder)
    }

    private fun installer(version: String, content: String = version, processor: String = "arm64"): Path =
        updates.resolve("KaTTY-$version-$processor.msi").also { Files.createDirectories(updates); it.writeText(content) }

    @Test
    fun theInstalledApplicationIsTheOneInTheFolderOfTheInstallerForTheUser() {
        val installed = assertIs<WindowsLocation.Installed>(locateWindowsInstallation(launcher.toString(), local.toString()))
        assertEquals(local.resolve("KaTTY").toAbsolutePath(), installed.folder)
        assertEquals(local.resolve("KaTTY-updates").toAbsolutePath(), installed.updates)
        // Windows does not tell the case apart.
        assertIs<WindowsLocation.Installed>(locateWindowsInstallation(launcher.toString().uppercase(), local.toString()))
        for (other in listOf(null, "", local.resolve("Other/KaTTY.exe").toString(), folder.resolve("Program Files/KaTTY/KaTTY.exe").toString())) {
            assertEquals(WindowsLocation.Unavailable(UpdateUnavailable.NOT_PACKAGED), locateWindowsInstallation(other, local.toString()), other)
        }
        assertEquals(WindowsLocation.Unavailable(UpdateUnavailable.NOT_PACKAGED), locateWindowsInstallation(launcher.toString(), null))
    }

    @Test
    fun aDownloadThatChecksWaitsUnderTheNameOfItsVersionAndReplacesTheOneThatWaited() {
        installer("1.0.11")
        val download = installation.downloadPath(v12).also { it.writeText("1.0.12") }
        installation.stage(download, v12, null)
        assertFalse(download.exists())
        assertEquals(listOf("KaTTY-1.0.12-arm64.msi"), Files.list(updates).use { files -> files.map { it.fileName.toString() }.toList() })
    }

    @Test
    fun aDownloadThatIsRefusedIsNotStaged() {
        val download = installation.downloadPath(v12).also { it.writeText("1.0.11") }
        assertEquals("the installer is not signed by Kodein", assertFailsWith<UpdateRejected> { installation.stage(download, v12, null) }.message)
        assertFalse(updates.resolve("KaTTY-1.0.12-arm64.msi").exists())
    }

    @Test
    fun theNewestInstallerThatChecksIsTakenBackAndTheRestIsDeleted() {
        installer("1.0.11")
        installer("1.0.12")
        val other = installer("1.0.13", processor = "x64")
        updates.resolve("download-KaTTY-1.0.14-arm64.msi").writeText("cut")
        assertEquals(v12, installation.takeBack(v11))
        assertTrue(updates.resolve("KaTTY-1.0.12-arm64.msi").exists())
        assertFalse(updates.resolve("KaTTY-1.0.11-arm64.msi").exists())
        assertFalse(updates.resolve("download-KaTTY-1.0.14-arm64.msi").exists())
        assertTrue(other.exists(), "an installer of another processor is not this one's")
    }

    @Test
    fun anInstallerThatIsNotNewerOrDoesNotCheckIsNotTakenBack() {
        installer("1.0.11")
        assertNull(installation.takeBack(v11))
        assertFalse(updates.resolve("KaTTY-1.0.11-arm64.msi").exists())
        installer("1.0.12", content = "tampered")
        assertNull(installation.takeBack(v11))
        assertFalse(updates.resolve("KaTTY-1.0.12-arm64.msi").exists())
    }

    @Test
    fun aFailedInstallationIsSaidOnceAndItsInstallerIsNotTakenBack() {
        installer("1.0.12")
        updates.resolve("install-failed").writeText("1.0.12\n1603\n")
        val failure = installation.failure()
        assertEquals(InstallFailure(v12, "KaTTY 1.0.12 could not be installed (msiexec ended with 1603): ${logs.resolve("install-msi.log")} says why"), failure)
        assertNull(installation.takeBack(v11))
        assertNull(installation.failure())
    }

    @Test
    fun quittingStartsTheFinisherWithTheInstallerThatWaits() {
        assertFalse(installation.installAtExit(v12, relaunch = true), "nothing waits")
        val msi = installer("1.0.12")
        assertTrue(installation.installAtExit(v12, relaunch = true))
        val finish = finished.single()
        assertEquals(msi, finish.msi)
        assertEquals(local.resolve("KaTTY"), finish.folder)
        assertEquals(launcher, finish.launcher)
        assertTrue(finish.relaunch)
        assertEquals(logs.resolve("install.log"), finish.log)
        assertEquals(updates.resolve("install-failed"), finish.failed)
    }

    @Test
    fun anApplicationThatIsNotInstalledDoesNothing() {
        val elsewhere = WindowsInstallation(UpdateTarget.WINDOWS_X64, WindowsLocation.Unavailable(UpdateUnavailable.NOT_PACKAGED), verifier, logs) { finished += it }
        assertEquals(UpdateUnavailable.NOT_PACKAGED, elsewhere.unavailable)
        assertNull(elsewhere.takeBack(v11))
        assertFalse(elsewhere.installAtExit(v12, relaunch = false))
        assertTrue(finished.isEmpty())
    }

    /** A verifier that is told what Windows says of the installer. */
    private fun verifierOf(facts: MsiVerifier.Facts) = object : MsiVerifier() {
        override fun read(msi: Path) = facts
    }

    private val kattys = MsiVerifier.Facts("Valid", KODEIN_WINDOWS_PUBLISHER, KATTY_UPGRADE_CODE.lowercase(), "1.0.12", "KaTTY")

    @Test
    fun anInstallerIsOnlyAcceptedWhenItIsKaTTYsOfItsVersionValidlySignedByKodein() {
        val msi = folder.resolve("KaTTY-1.0.12-x64.msi")
        verifierOf(kattys).verify(msi, v12)
        val refusals = listOf(
            kattys.copy(status = "NotSigned") to "the installer is not signed validly (NotSigned)",
            kattys.copy(status = "HashMismatch") to "the installer is not signed validly (HashMismatch)",
            kattys.copy(signer = "CN=KODEIN, O=KODEIN, L=Paris, S=Paris, C=FR") to "the installer is not signed by Kodein",
            kattys.copy(signer = "CN=KODEIN") to "the installer is not signed by Kodein",
            kattys.copy(upgradeCode = "{00000000-0000-0000-0000-000000000000}") to "the installer is not KaTTY's",
            kattys.copy(name = "KaSH") to "the installer is not KaTTY's",
            kattys.copy(version = "1.0.11") to "the installer has 1.0.11, not 1.0.12",
        )
        for ((facts, refusal) in refusals) {
            assertEquals(refusal, assertFailsWith<UpdateRejected>(facts.toString()) { verifierOf(facts).verify(msi, v12) }.message)
        }
    }

    private val onWindows = System.getProperty("os.name").startsWith("Windows")

    /** A msiexec of the test: a batch file that writes what it is given and ends with [code]. */
    private fun fakeMsiexec(code: Int): Path = folder.resolve("msiexec.cmd").also {
        it.writeText("@echo %* > \"${folder.resolve("msiexec-arguments.txt")}\"\r\n@exit /b $code\r\n")
    }

    private fun finish(relaunch: Boolean = false, version: String = "1.0.12"): WindowsFinish {
        Files.createDirectories(launcher.parent)
        return WindowsFinish(
            installer(version), AppVersion.parse(version)!!, launcher.parent, launcher, relaunch,
            logs.resolve("install.log"), logs.resolve("install-msi.log"), updates.resolve("install-failed"),
        )
    }

    private fun Process.awaitEnd() = assertTrue(waitFor(3, TimeUnit.MINUTES), "the finisher did not end")

    @Test
    fun theFinisherInstallsWithMsiexecAndDeletesTheInstaller() {
        assumeTrue("Windows only", onWindows)
        val finish = finish()
        startWindowsFinisher(finish, msiexec = fakeMsiexec(0).toString()).awaitEnd()
        val arguments = folder.resolve("msiexec-arguments.txt").readText()
        assertTrue("/i \"${finish.msi}\" /qn /norestart /l*v \"${finish.msiLog}\"" in arguments, arguments)
        assertFalse(finish.msi.exists())
        assertFalse(finish.failed.exists())
        assertTrue("msiexec ended with 0" in finish.log.readText(), finish.log.readText())
    }

    @Test
    fun aFailedInstallationIsWrittenForTheNextLaunch() {
        assumeTrue("Windows only", onWindows)
        val finish = finish()
        startWindowsFinisher(finish, msiexec = fakeMsiexec(1603).toString()).awaitEnd()
        assertTrue(finish.msi.exists())
        assertEquals(listOf("1.0.12", "1603"), Files.readAllLines(finish.failed).map(String::trim).filter(String::isNotEmpty))
    }

    @Test
    fun theFinisherWaitsForWhatRunsFromTheFolderOfTheApplication() {
        assumeTrue("Windows only", onWindows)
        val finish = finish()
        // A program of the folder, which runs for about three seconds.
        val ping = launcher.parent.resolve("ping.exe")
        Files.copy(Path.of(System.getenv("SystemRoot"), "System32", "PING.EXE"), ping)
        val running = ProcessBuilder(ping.toString(), "-n", "4", "127.0.0.1").redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        val started = System.nanoTime()
        startWindowsFinisher(finish, msiexec = fakeMsiexec(0).toString()).awaitEnd()
        val waited = (System.nanoTime() - started) / 1_000_000
        assertFalse(running.isAlive)
        assertTrue(waited >= 2_000, "the finisher installed after $waited ms, while the program ran")
        assertFalse(finish.msi.exists())
    }

    /** An installer that `packageMsi` made, which `KATTY_TEST_MSI` names: what the verifier reads of it, and its refusal when it is not KODEIN's. */
    @Test
    fun theVerifierReadsAnInstallerOfKaTTY() {
        val path = System.getenv("KATTY_TEST_MSI")
        assumeTrue("KATTY_TEST_MSI names no installer", onWindows && path != null && Files.isRegularFile(Path.of(path)))
        val msi = Path.of(path!!)
        val facts = MsiVerifier().read(msi)
        assertEquals(KATTY_UPGRADE_CODE, facts.upgradeCode.uppercase())
        assertEquals("KaTTY", facts.name)
        val version = AppVersion.parse(facts.version)!!
        val signed = facts.status == "Valid" && facts.signer == KODEIN_WINDOWS_PUBLISHER
        if (signed) {
            MsiVerifier().verify(msi, version)
            assertEquals("the installer has $version, not 1.0.99999", assertFailsWith<UpdateRejected> { MsiVerifier().verify(msi, AppVersion.parse("1.0.99999")!!) }.message)
            val other = MsiVerifier(upgradeCode = "{00000000-0000-0000-0000-000000000000}")
            assertEquals("the installer is not KaTTY's", assertFailsWith<UpdateRejected> { other.verify(msi, version) }.message)
        } else {
            assertEquals("the installer is not signed validly (${facts.status})", assertFailsWith<UpdateRejected> { MsiVerifier().verify(msi, version) }.message)
        }
    }
}
