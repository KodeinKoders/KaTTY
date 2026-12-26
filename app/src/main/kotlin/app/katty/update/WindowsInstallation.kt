package app.katty.update

import app.katty.core.AppVersion
import app.katty.core.UpdateTarget
import app.katty.core.UpdateUnavailable
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.concurrent.TimeUnit

private val logger = LoggerFactory.getLogger("app.katty.update.WindowsInstallation")

/**
 * The publisher of KaTTY's installers: the whole subject of KODEIN's certificate of Azure Artifact Signing (the company's identity, which Microsoft
 * validated). **Provisional**: it is the subject that the certificate profile shows, and no installer signed with it has been read yet.
 */
internal const val KODEIN_WINDOWS_PUBLISHER = "CN=KODEIN, O=KODEIN, L=Rambouillet, S=Yvelines, C=FR"

/**
 * The upgrade code of KaTTY's installer (`upgradeUuid` of `app/build.gradle.kts`, which never changes): KaSH's installers have the same publisher,
 * and only KaTTY's may be installed.
 */
internal const val KATTY_UPGRADE_CODE = "{3D7E1EC7-2D56-42A7-84D8-F6C04D427BB0}"

/** Windows PowerShell, which every Windows has, by its path: the one of the `PATH` could be another program. */
private val windowsPowerShell: String
    get() = Path.of(System.getenv("SystemRoot") ?: "C:\\Windows", "System32", "WindowsPowerShell", "v1.0", "powershell.exe").toString()

/** Where the application of Windows is, as far as updating it goes. */
internal sealed interface WindowsLocation {
    /** Installed by its installer, for the user: [folder] is `%LOCALAPPDATA%\KaTTY`, and new versions wait in [updates], which is not in it. */
    data class Installed(val folder: Path, val launcher: Path, val updates: Path) : WindowsLocation

    data class Unavailable(val reason: UpdateUnavailable) : WindowsLocation
}

/**
 * The application that runs, from the path of its launcher that jpackage gives in `jpackage.app-path` (`…\KaTTY\KaTTY.exe`, measured): it is the
 * installed one when it is where the installer for the user puts it, `%LOCALAPPDATA%\KaTTY`. Anything else (Gradle, a jar, a copy of the folder,
 * an installation for all the users that an administrator made) is not one that an installer of the user can replace.
 */
internal fun locateWindowsInstallation(
    appPath: String? = System.getProperty("jpackage.app-path"),
    localAppData: String? = System.getenv("LOCALAPPDATA"),
): WindowsLocation {
    val launcher = appPath?.takeIf { it.isNotBlank() }?.let { Path.of(it).toAbsolutePath().normalize() }
    val local = localAppData?.takeIf { it.isNotBlank() }?.let { Path.of(it).toAbsolutePath().normalize() }
    if (launcher == null || local == null) return WindowsLocation.Unavailable(UpdateUnavailable.NOT_PACKAGED)
    val folder = local.resolve("KaTTY")
    // Windows does not tell the case of a path apart.
    if (!launcher.toString().equals(folder.resolve("KaTTY.exe").toString(), ignoreCase = true)) return WindowsLocation.Unavailable(UpdateUnavailable.NOT_PACKAGED)
    return WindowsLocation.Installed(folder, launcher, local.resolve("KaTTY-updates"))
}

/** What the finisher of Windows is given ([startWindowsFinisher]). */
internal data class WindowsFinish(
    val msi: Path,
    val version: AppVersion,
    val folder: Path,
    val launcher: Path,
    val relaunch: Boolean,
    /** Where it writes what it does, and where msiexec writes its own log. */
    val log: Path,
    val msiLog: Path,
    /** Where it writes the version and the exit code of msiexec when the installation fails. */
    val failed: Path,
)

/**
 * The installer of Windows: it is downloaded to [WindowsLocation.Installed.updates], checked by [verifier] and kept there, named after its version
 * ([UpdateTarget.fileName]). When the application quits, [finish] waits for it to have exited, installs the installer with msiexec, for the user and
 * silently (an installer of a later version replaces the one that is installed: its upgrade code), and opens the new version when asked. Whether it
 * succeeded is known at the next launch: a failure is written in [WindowsFinish.failed], said once, and that installer deleted.
 */
internal class WindowsInstallation(
    override val target: UpdateTarget,
    private val location: WindowsLocation,
    private val verifier: MsiVerifier,
    /** Where the finisher writes its logs (the support folder's `updates`). */
    private val logs: Path,
    private val finish: (WindowsFinish) -> Unit = { startWindowsFinisher(it) },
) : Installation {
    override val unavailable: UpdateUnavailable? get() = (location as? WindowsLocation.Unavailable)?.reason

    private val installed get() = location as? WindowsLocation.Installed

    private val failedFile: Path? get() = installed?.updates?.resolve("install-failed")

    override fun downloadPath(version: AppVersion): Path {
        val updates = installed?.updates ?: throw UpdateRejected("the application cannot update itself")
        Files.createDirectories(updates)
        return updates.resolve("download-${target.fileName(version)}")
    }

    override fun stage(download: Path, version: AppVersion, signature: String?) {
        val updates = installed?.updates ?: throw UpdateRejected("the application cannot update itself")
        verifier.verify(download, version)
        installers().forEach { (path, _) -> Files.deleteIfExists(path) }
        val staged = updates.resolve(target.fileName(version))
        Files.move(download, staged, StandardCopyOption.REPLACE_EXISTING)
        logger.info("KaTTY {} is ready in {}", version, staged)
    }

    override fun failure(): InstallFailure? {
        val file = failedFile?.takeIf { Files.isRegularFile(it) } ?: return null
        val lines = runCatching { Files.readAllLines(file) }.getOrDefault(emptyList()).map(String::trim)
        deleteOrLog(file)
        val version = lines.getOrNull(0)?.let(AppVersion::parse)
        // That installer is not taken back: it would fail again at each quit.
        if (version != null) installers().filter { it.second == version }.forEach { (path, _) -> deleteOrLog(path) }
        val what = if (version != null) "KaTTY $version" else "the new version"
        return InstallFailure(version, "$what could not be installed (msiexec ended with ${lines.getOrNull(1) ?: "an error"}): ${logs.resolve("install-msi.log")} says why")
    }

    override fun takeBack(current: AppVersion?): AppVersion? {
        val updates = installed?.updates ?: return null
        // What a download that was stopped left.
        try {
            Files.list(updates).use { files -> files.filter { it.fileName.toString().let { name -> name.startsWith("download-") || name.endsWith(".part") } }.toList() }
                .forEach(Files::deleteIfExists)
        } catch (e: Exception) {
            logger.warn("Could not delete the downloads that were stopped", e)
        }
        val waiting = installers().sortedByDescending { it.second }
        val ready = waiting.firstOrNull()?.takeIf { (path, version) ->
            current != null && version > current && runCatching { verifier.verify(path, version) }
                .onFailure { logger.info("{} is not taken back: {}", path, it.message) }.isSuccess
        }
        waiting.filter { it != ready }.forEach { (path, _) ->
            logger.info("Deleting {}: it is not a newer version that checks", path)
            deleteOrLog(path)
        }
        return ready?.second
    }

    override fun installAtExit(version: AppVersion, relaunch: Boolean): Boolean {
        val installed = installed ?: return false
        val msi = installed.updates.resolve(target.fileName(version))
        if (!Files.isRegularFile(msi)) return false
        return try {
            finish(
                WindowsFinish(
                    msi, version, installed.folder, installed.launcher, relaunch,
                    logs.resolve("install.log"), logs.resolve("install-msi.log"), installed.updates.resolve("install-failed"),
                ),
            )
            logger.info("KaTTY {} is installed from {} once this one has exited", version, msi)
            true
        } catch (e: Exception) {
            logger.warn("Could not start the installation of KaTTY {}", version, e)
            false
        }
    }

    /** The installers of this processor that wait in the folder of the updates, with their versions. */
    private fun installers(): List<Pair<Path, AppVersion>> {
        val updates = installed?.updates?.takeIf { Files.isDirectory(it) } ?: return emptyList()
        val name = Regex("""KaTTY-([0-9.]+)-${Regex.escape(target.processor ?: "")}\.msi""")
        return Files.list(updates).use { files ->
            files.toList().mapNotNull { path ->
                name.matchEntire(path.fileName.toString())?.groupValues?.get(1)?.let(AppVersion::parse)?.let { path to it }
            }
        }
    }
}

/**
 * What decides that an installer may be installed: Windows says that its Authenticode signature is valid (a certificate that Windows trusts,
 * and a file that is the one that was signed), the signer is KODEIN ([publisher], the whole subject), and it is KaTTY's installer (its upgrade code
 * and its name) of the version that the manifest says. Windows PowerShell reads them (`Get-AuthenticodeSignature`, and the `Property` table
 * through Windows Installer's objects). The manifest, its address and the network are not trusted for that.
 */
internal open class MsiVerifier(
    private val publisher: String = KODEIN_WINDOWS_PUBLISHER,
    private val upgradeCode: String = KATTY_UPGRADE_CODE,
) {
    /** What Windows says of an installer: the status of its signature and its signer, and properties of its database. */
    data class Facts(val status: String, val signer: String, val upgradeCode: String, val version: String, val name: String)

    open fun verify(msi: Path, expected: AppVersion) {
        val facts = read(msi)
        if (facts.status != "Valid") throw UpdateRejected("the installer is not signed validly (${facts.status})")
        if (facts.signer != publisher) {
            logger.info("The installer {} is signed by {}", msi, facts.signer)
            throw UpdateRejected("the installer is not signed by Kodein")
        }
        if (!facts.upgradeCode.equals(upgradeCode, ignoreCase = true) || facts.name != "KaTTY") throw UpdateRejected("the installer is not KaTTY's")
        if (AppVersion.parse(facts.version) != expected) throw UpdateRejected("the installer has ${facts.version}, not $expected")
    }

    /** Reads [msi] with Windows PowerShell. */
    open fun read(msi: Path): Facts {
        val process = ProcessBuilder(windowsPowerShell, "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded(READ_MSI))
            .apply { environment()["KATTY_MSI"] = msi.toString() }
            .redirectErrorStream(true)
            .redirectInput(ProcessBuilder.Redirect.from(File("NUL")))
            .start()
        val output = StringBuilder()
        val reader = Thread { output.append(process.inputStream.bufferedReader().readText()) }.also { it.isDaemon = true; it.start() }
        if (!process.waitFor(2, TimeUnit.MINUTES)) {
            process.destroyForcibly()
            throw UpdateRejected("the installer could not be read")
        }
        reader.join(1000)
        val values = output.lines().mapNotNull { line -> line.indexOf('=').takeIf { it > 0 }?.let { line.substring(0, it) to line.substring(it + 1).trim() } }.toMap()
        if (process.exitValue() != 0 || "status" !in values) {
            logger.info("The installer {} could not be read: {}", msi, output.trim())
            throw UpdateRejected("the installer could not be read")
        }
        return Facts(
            values["status"].orEmpty(), values["signer"].orEmpty(), values["UpgradeCode"].orEmpty(), values["ProductVersion"].orEmpty(), values["ProductName"].orEmpty(),
        )
    }

    private companion object {
        // The path is in KATTY_MSI, not in the script: nothing of it is read as PowerShell.
        val READ_MSI = """
            ${'$'}ErrorActionPreference = 'Stop'
            ${'$'}ProgressPreference = 'SilentlyContinue'
            ${'$'}signature = Get-AuthenticodeSignature -LiteralPath ${'$'}env:KATTY_MSI
            "status=${'$'}(${'$'}signature.Status)"
            "signer=${'$'}(if (${'$'}signature.SignerCertificate) { ${'$'}signature.SignerCertificate.Subject })"
            ${'$'}installer = New-Object -ComObject WindowsInstaller.Installer
            ${'$'}database = ${'$'}installer.OpenDatabase(${'$'}env:KATTY_MSI, 0)
            foreach (${'$'}name in 'UpgradeCode', 'ProductVersion', 'ProductName') {
                ${'$'}view = ${'$'}database.OpenView("SELECT ``Value`` FROM ``Property`` WHERE ``Property`` = '${'$'}name'")
                ${'$'}view.Execute()
                ${'$'}record = ${'$'}view.Fetch()
                "${'$'}name=${'$'}(if (${'$'}record) { ${'$'}record.StringData(1) })"
                ${'$'}view.Close()
            }
        """.trimIndent()
    }
}

/** A script for `-EncodedCommand`: UTF-16LE in Base64, which runs whatever the execution policy (Windows PowerShell runs no file by default). */
private fun encoded(script: String): String = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))

/**
 * Starts what installs the new version once the application has exited, in a process of its own (Windows PowerShell), which outlives it (measured
 * with a program that jpackage packaged: a process that it started went on after it, and its launcher, had exited). It waits until nothing runs
 * from [WindowsFinish.folder] any more (the launcher of jpackage runs the JVM in a second `KaTTY.exe`, and another KaTTY may run from there), two
 * minutes at most: when one still runs, it installs nothing, and the installer waits for the next quit. It then runs msiexec, silently and without
 * restarting Windows, deletes the installer when it succeeded and opens the new version when asked, or writes the failure for the next launch.
 */
internal fun startWindowsFinisher(finish: WindowsFinish, msiexec: String = Path.of(System.getenv("SystemRoot") ?: "C:\\Windows", "System32", "msiexec.exe").toString()): Process {
    Files.createDirectories(finish.log.parent)
    val environment = mapOf(
        "KATTY_MSI" to finish.msi.toString(),
        "KATTY_VERSION" to finish.version.toString(),
        "KATTY_FOLDER" to finish.folder.toString(),
        "KATTY_LAUNCHER" to finish.launcher.toString(),
        "KATTY_RELAUNCH" to finish.relaunch.toString(),
        "KATTY_MSI_LOG" to finish.msiLog.toString(),
        "KATTY_FAILED" to finish.failed.toString(),
        "KATTY_MSIEXEC" to msiexec,
    )
    return ProcessBuilder(windowsPowerShell, "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded(FINISH_WINDOWS))
        .apply { environment().putAll(environment) }
        .redirectInput(ProcessBuilder.Redirect.from(File("NUL")))
        .redirectErrorStream(true)
        .redirectOutput(ProcessBuilder.Redirect.appendTo(finish.log.toFile()))
        .start()
}

private val FINISH_WINDOWS = """
    # Windows PowerShell writes its progress ("Preparing modules for first use") as CLIXML to an output that is not a console: the log.
    ${'$'}ProgressPreference = 'SilentlyContinue'
    ${'$'}folder = ${'$'}env:KATTY_FOLDER.TrimEnd('\') + '\'
    function Running { @(Get-Process -ErrorAction SilentlyContinue | Where-Object { ${'$'}_.Path -and ${'$'}_.Path.StartsWith(${'$'}folder, [StringComparison]::OrdinalIgnoreCase) }) }
    "${'$'}(Get-Date -Format o) Installing KaTTY ${'$'}env:KATTY_VERSION once nothing runs from ${'$'}folder"
    ${'$'}waited = 0
    while ((Running).Count -gt 0 -and ${'$'}waited -lt 600) { Start-Sleep -Milliseconds 200; ${'$'}waited++ }
    if ((Running).Count -gt 0) { "KaTTY still runs from ${'$'}{folder}: the installer waits for the next quit"; exit 0 }
    ${'$'}process = Start-Process -FilePath ${'$'}env:KATTY_MSIEXEC -Wait -PassThru -ArgumentList @('/i', "`"${'$'}env:KATTY_MSI`"", '/qn', '/norestart', '/l*v', "`"${'$'}env:KATTY_MSI_LOG`"")
    ${'$'}code = ${'$'}process.ExitCode
    "${'$'}(Get-Date -Format o) msiexec ended with ${'$'}code"
    # 3010: installed, and Windows asks for a restart, which it is not given.
    if (${'$'}code -eq 0 -or ${'$'}code -eq 3010) {
        Remove-Item -LiteralPath ${'$'}env:KATTY_MSI -Force -ErrorAction SilentlyContinue
        if (${'$'}env:KATTY_RELAUNCH -eq 'true') {
            ${'$'}launcher = ${'$'}env:KATTY_LAUNCHER
            # The new KaTTY, and the programs of its terminals, are not given what this script was.
            Get-ChildItem Env:KATTY_* | ForEach-Object { Remove-Item -LiteralPath "Env:${'$'}(${'$'}_.Name)" }
            "Opening ${'$'}launcher"
            Start-Process -FilePath ${'$'}launcher
        }
    } else {
        Set-Content -LiteralPath ${'$'}env:KATTY_FAILED -Value @(${'$'}env:KATTY_VERSION, ${'$'}code)
    }
""".trimIndent()

/** Deletes [path], and says what it could not delete. */
private fun deleteOrLog(path: Path) {
    try {
        Files.deleteIfExists(path)
    } catch (e: IOException) {
        logger.warn("Could not delete {}", path, e)
    }
}
