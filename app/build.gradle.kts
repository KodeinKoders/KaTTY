import org.gradle.jvm.toolchain.JvmVendorSpec
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.inject.Inject

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.buildconfig)
    alias(libs.plugins.kotlin.plugin.compose)
    alias(libs.plugins.compose.multiplatform)
}

// The class whose `main` starts the application.
val mainClassName = "app.katty.MainKt"

buildConfig {
    packageName("app.katty")
    // The version of the project, declared once in the root build script: the About panel says it, and it is the bundle's `packageVersion`.
    buildConfigField("VERSION", project.version.toString())
    // The class whose `main` starts the application: on Linux the windows' class is named after it, which the menu entry has to say.
    buildConfigField("MAIN_CLASS", mainClassName)
    // The short hash of the commit it is built from, which tells two builds of the same version apart; "unknown" outside a git checkout.
    val commit = providers.exec {
        commandLine("git", "rev-parse", "--short", "HEAD")
        isIgnoreExitValue = true
    }.standardOutput.asText.map { it.trim().ifEmpty { "unknown" } }.orElse("unknown")
    buildConfigField("GIT_COMMIT", commit)
    // The branch it is built on, which the About panel says when it is not main; empty for a detached HEAD and outside a git checkout.
    val branch = providers.exec {
        commandLine("git", "branch", "--show-current")
        isIgnoreExitValue = true
    }.standardOutput.asText.map { it.trim() }.orElse("")
    buildConfigField("GIT_BRANCH", branch)
    // When the commit it is built from was made, which the About panel says: the committer's date, with its offset (`2026-11-03T19:43:42+01:00`),
    // the same for every build of the commit; empty outside a git checkout.
    val commitDate = providers.exec {
        commandLine("git", "log", "-1", "--format=%cI", "HEAD")
        isIgnoreExitValue = true
    }.standardOutput.asText.map { it.trim() }.orElse("")
    buildConfigField("GIT_COMMIT_DATE", commitDate)
}

val jvmToolchainVersion = findProperty("jvm.toolchain")!!.toString().toInt()

kotlin {
    // Jewel's decorated window draws the title bar of the window and needs the JetBrains Runtime for it (it is what gives the native
    // buttons of macOS a place in our title bar). It has the same Java as the other modules, so FFM is final.
    jvmToolchain {
        languageVersion = JavaLanguageVersion.of(jvmToolchainVersion)
        vendor = JvmVendorSpec.JETBRAINS
    }
}

// Jewel's icons depend on IntelliJ's fork of kotlinx-coroutines, which has the same classes under another group: Gradle kept both jars, and which
// one is loaded depends on their order. The packaged application has them in alphabetical order, the fork first, and the code compiled against
// kotlinx-coroutines failed in it (the fork's Job has no `cancel$default`). The icons only use the API of kotlinx-coroutines itself (checked on
// Jewel 0.41 and 0.42), which replaces the fork.
val coroutinesFork = libs.kotlinx.coroutines.intellij.get().module.toString()
val coroutines = libs.kotlinx.coroutines.asProvider().get().let { "${it.module}:${it.versionConstraint.requiredVersion}" }
configurations.configureEach {
    resolutionStrategy.dependencySubstitution {
        substitute(module(coroutinesFork))
            .using(module(coroutines))
            .because("IntelliJ's fork has the classes of kotlinx-coroutines, and code compiled against kotlinx-coroutines fails with it")
    }
}

dependencies {
    implementation(projects.appCore)
    implementation(projects.terminal)
    implementation(projects.terminalCompose)
    implementation(projects.terminalThemes)

    // Jewel has its own components: the Material ones are not wanted.
    implementation(compose.desktop.currentOs) { exclude(group = "org.jetbrains.compose.material") }

    implementation(libs.compose.foundation)
    implementation(libs.compose.runtime)

    // The desktop of Linux is asked through D-Bus (the portals of freedesktop): the appearance, for the theme that follows the system. The transport
    // is the JDK's own Unix domain sockets, with no native library.
    implementation(libs.dbus.java.core)
    implementation(libs.dbus.java.transport.native.unixsocket)

    implementation(libs.jewel.decorated.window)
    implementation(libs.jewel.int.ui)

    implementation(libs.kotlinx.coroutines.swing)

    implementation(libs.slf4j.api)

    // Prints the logs of the libraries that log with SLF4J.
    runtimeOnly(libs.slf4j.simple)

    // sh(), which starts a script with TestProgram on Windows.
    testImplementation(testFixtures(projects.terminal))
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.compose.ui.test.junit4)
}

// pty4j starts every program through an executable of its jar (pty4j-unix-spawn-helper, extracted when it runs), which JetBrains signed without the
// hardened runtime: Apple refuses to notarize an application that has one, even inside a jar, and Compose only signs the libraries of the jars
// (.dylib and .jnilib). So when the application is signed, the jars of its runtime classpath go through this transform, which signs that
// executable again, with the identity that Compose signs with and the hardened runtime. A jar without it is given as it is.
abstract class SignSpawnHelper : TransformAction<SignSpawnHelper.Parameters> {
    interface Parameters : TransformParameters {
        @get:Input
        val identity: Property<String>

        @get:Input
        @get:Optional
        val keychain: Property<String>
    }

    @get:Inject
    abstract val exec: ExecOperations

    @get:InputArtifact
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val input: Provider<FileSystemLocation>

    override fun transform(outputs: TransformOutputs) {
        val jar = input.get().asFile
        val helper = ZipFile(jar).use { zip -> zip.getEntry(SPAWN_HELPER)?.let { entry -> zip.getInputStream(entry).use { it.readBytes() } } }
        if (helper == null) {
            outputs.file(input)
            return
        }
        val unpacked = Files.createTempFile("pty4j-unix-spawn-helper", "")
        try {
            Files.write(unpacked, helper)
            exec.exec {
                commandLine(
                    listOf("codesign", "--force", "--options", "runtime", "--timestamp", "--sign", parameters.identity.get()) +
                        (parameters.keychain.orNull?.let { listOf("--keychain", it) } ?: emptyList()) +
                        unpacked.toString()
                )
            }
            val signed = Files.readAllBytes(unpacked)
            ZipFile(jar).use { zip ->
                ZipOutputStream(outputs.file(jar.name).outputStream().buffered()).use { out ->
                    for (entry in zip.entries()) {
                        out.putNextEntry(ZipEntry(entry.name).apply { time = entry.time })
                        if (entry.name == SPAWN_HELPER) out.write(signed) else zip.getInputStream(entry).use { it.copyTo(out) }
                        out.closeEntry()
                    }
                }
            }
        } finally {
            Files.deleteIfExists(unpacked)
        }
    }

    private companion object {
        const val SPAWN_HELPER = "resources/com/pty4j/native/darwin/pty4j-unix-spawn-helper"
    }
}

// The properties that turn Compose's signing on and name its identity (in ~/.gradle/gradle.properties or given with -P), read as Compose reads them:
// an identity without its prefix is a Developer ID.
val macSigningIdentity = providers.gradleProperty("compose.desktop.mac.signing.identity").map { identity ->
    if (identity.startsWith("Developer ID Application: ")) identity else "Developer ID Application: $identity"
}
val macSigningKeychain = providers.gradleProperty("compose.desktop.mac.signing.keychain")
if (providers.gradleProperty("compose.desktop.mac.sign").orNull.toBoolean()) {
    val spawnHelperSigned = Attribute.of("app.katty.spawnHelperSigned", Boolean::class.javaObjectType)
    dependencies {
        attributesSchema { attribute(spawnHelperSigned) }
        artifactTypes.getByName("jar") { attributes.attribute(spawnHelperSigned, false) }
        registerTransform(SignSpawnHelper::class) {
            from.attribute(spawnHelperSigned, false).attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "jar")
            to.attribute(spawnHelperSigned, true).attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "jar")
            parameters {
                identity = macSigningIdentity
                keychain = macSigningKeychain
            }
        }
    }
    // The classpath that Compose packages.
    configurations.runtimeClasspath { attributes.attribute(spawnHelperSigned, true) }
}

// A complete notarization (`notarize`): the application is notarized and stapled first, then put in the disk image, which is signed, notarized and
// stapled. Compose's `notarizeDmg` notarizes the disk image only, unsigned, so the application that is copied out of it had no ticket, and macOS
// asked Apple at its first launch (refused offline); it also only takes an Apple ID, and a CI wants an App Store Connect API key, which belongs to
// the team and not to a person. So both submissions are `notarize.sh`'s. Each takes minutes, the first ones of a team took more than an hour.
// The credentials are only read when a task runs: a build without them configures these tasks as any other (`./gradlew tasks`).
abstract class Notarize : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val script: RegularFileProperty

    /** The application (a folder) or the disk image. */
    @get:Internal
    abstract val target: Property<File>

    /** The path of the .p8 file of an App Store Connect API key, its key ID and its issuer ID: used when the path is given, before the Apple ID. */
    @get:Internal
    abstract val apiKey: Property<String>

    @get:Internal
    abstract val apiKeyId: Property<String>

    @get:Internal
    abstract val apiIssuer: Property<String>

    /** Else an Apple ID, its team and an app-specific password of it: Compose's properties. */
    @get:Internal
    abstract val appleId: Property<String>

    @get:Internal
    abstract val teamId: Property<String>

    @get:Internal
    abstract val password: Property<String>

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun notarize() {
        // An empty path is none, so that `-Pmacos.notarization.key=` takes the Apple ID when a key is set in ~/.gradle/gradle.properties.
        val key = apiKey.orNull?.takeIf { it.isNotBlank() }
        val credentials = if (key != null) {
            mapOf(
                "KATTY_NOTARY_KEY" to key,
                "KATTY_NOTARY_KEY_ID" to apiKeyId.required("macos.notarization.keyID"),
                "KATTY_NOTARY_ISSUER" to apiIssuer.required("macos.notarization.issuerID"),
            )
        } else {
            mapOf(
                "KATTY_NOTARY_APPLE_ID" to appleId.required("compose.desktop.mac.notarization.appleID", orKey = true),
                "KATTY_NOTARY_TEAM_ID" to teamId.required("compose.desktop.mac.notarization.teamID", orKey = true),
                "KATTY_NOTARY_PASSWORD" to password.required("compose.desktop.mac.notarization.password", orKey = true),
            )
        }
        exec.exec {
            commandLine("sh", script.get().asFile, target.get())
            // Not on the command line, which any process of the machine can read.
            environment(credentials)
        }
    }

    private fun Property<String>.required(name: String, orKey: Boolean = false): String = orNull ?: throw GradleException(
        "Notarizing needs the Gradle property $name" + if (orKey) ", or an API key: macos.notarization.key, .keyID and .issuerID" else ""
    )
}

// The disk image that jpackage makes is not signed (only the application in it is), which Apple recommends.
abstract class SignDmg : DefaultTask() {
    @get:Internal
    abstract val dmg: RegularFileProperty

    @get:Internal
    abstract val identity: Property<String>

    @get:Internal
    abstract val keychain: Property<String>

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun sign() {
        val identity = identity.orNull
            ?: throw GradleException("Signing needs the Gradle properties compose.desktop.mac.sign and compose.desktop.mac.signing.identity")
        exec.exec {
            commandLine(
                listOf("codesign", "--force", "--timestamp", "--sign", identity) +
                    (keychain.orNull?.let { listOf("--keychain", it) } ?: emptyList()) +
                    dmg.get().asFile.path
            )
        }
    }
}

val dmgFile = layout.buildDirectory.file("compose/binaries/main/dmg/KaTTY-${project.version}.dmg")

fun Notarize.credentials() {
    script = layout.projectDirectory.file("notarize.sh")
    apiKey = providers.gradleProperty("macos.notarization.key")
    apiKeyId = providers.gradleProperty("macos.notarization.keyID")
    apiIssuer = providers.gradleProperty("macos.notarization.issuerID")
    appleId = providers.gradleProperty("compose.desktop.mac.notarization.appleID")
    teamId = providers.gradleProperty("compose.desktop.mac.notarization.teamID")
    password = providers.gradleProperty("compose.desktop.mac.notarization.password")
}

// Submissions to Apple and signatures, whose results are not files that Gradle could compare: both are made each time they are asked for.
val notarizeApp = tasks.register<Notarize>("notarizeApp") {
    group = "compose desktop"
    description = "Notarizes the application that createDistributable makes, and staples the ticket to it."
    dependsOn("createDistributable")
    outputs.upToDateWhen { false }
    credentials()
    target = layout.buildDirectory.dir("compose/binaries/main/app/KaTTY.app").map { it.asFile }
}

val signDmg = tasks.register<SignDmg>("signDmg") {
    group = "compose desktop"
    description = "Signs the disk image that packageDmg makes, with the identity of the application."
    dependsOn("packageDmg")
    outputs.upToDateWhen { false }
    dmg = dmgFile
    identity = macSigningIdentity
    keychain = macSigningKeychain
}

val notarizeSignedDmg = tasks.register<Notarize>("notarizeSignedDmg") {
    group = "compose desktop"
    description = "Notarizes the disk image that signDmg signs, and staples the ticket to it."
    dependsOn(signDmg)
    outputs.upToDateWhen { false }
    credentials()
    target = dmgFile.map { it.asFile }
}

// The disk image is made of the application once it is stapled. Compose registers its tasks once this script has run, so they are taken as they come.
tasks.matching { it.name == "packageDmg" }.configureEach { mustRunAfter(notarizeApp) }

tasks.register("notarize") {
    group = "compose desktop"
    description = "Notarizes the application and the signed disk image that holds it, and staples a ticket to each."
    dependsOn(notarizeApp, notarizeSignedDmg)
}

// The icon of the application is the logo of the repository on a rounded square of this colour, the shape that macOS wants: since macOS 26 it puts
// the icon of another shape on a grey one. The colour is the one that the logo was cut out of.
val iconBackground = "#FDDDD6"
val appIconFile = layout.buildDirectory.file("icons/icon.png")
val appIcon = tasks.register<Exec>("appIcon") {
    group = "build"
    description = "Draws the icon of the application (icon.png): the logo on a rounded square."
    val logo = rootProject.file("logo.png")
    inputs.file(logo)
    inputs.file("make-icon.java")
    inputs.property("background", iconBackground)
    outputs.file(appIconFile)
    // In a Java process of its own, without a screen: AWT in the process of Gradle would give it an icon in the Dock.
    val java = javaToolchains.launcherFor {
        languageVersion = JavaLanguageVersion.of(jvmToolchainVersion)
        vendor = JvmVendorSpec.JETBRAINS
    }.get().executablePath.asFile.absolutePath
    commandLine(java, "-Djava.awt.headless=true", "make-icon.java", logo.absolutePath, iconBackground, appIconFile.get().asFile.absolutePath)
}

// The logo is the icon of the windows, and the icon of the application the one of the Dock while the application runs: they are resources of it.
tasks.processResources {
    from(rootProject.file("logo.png")) { into("app/katty") }
    from(appIcon) { into("app/katty") }
}

// The system that builds, which is the one the application is packaged for: jpackage only makes the packages of the system it runs on.
val buildsOnWindows = System.getProperty("os.name").startsWith("Windows")
val buildsOnLinux = System.getProperty("os.name").startsWith("Linux")

// The icon of the application that is packaged on macOS (the bundle and its disk image) is made from the same icon, with the tools of macOS.
val macIcon = tasks.register<Exec>("macIcon") {
    group = "build"
    description = "Makes the macOS icon (KaTTY.icns) of the packaged application from the icon of the application."
    val icns = layout.buildDirectory.file("icons/KaTTY.icns")
    inputs.files(appIcon)
    inputs.file("make-icns.sh")
    outputs.file(icns)
    commandLine("sh", "make-icns.sh", appIconFile.get().asFile.absolutePath, icns.get().asFile.absolutePath)
}

// The icon of the application that is packaged on Windows (its executable, its installer, its Start menu entry) is the logo as it is, on a transparent
// background, as the icons of Windows are: the rounded square is the shape of macOS.
val windowsIcon = tasks.register<Exec>("windowsIcon") {
    group = "build"
    description = "Makes the Windows icon (KaTTY.ico) of the packaged application from the logo."
    val logo = rootProject.file("logo.png")
    val ico = layout.buildDirectory.file("icons/KaTTY.ico")
    inputs.file(logo)
    inputs.file("make-ico.java")
    outputs.file(ico)
    // In a Java process of its own, without a screen, as `appIcon`.
    val java = javaToolchains.launcherFor {
        languageVersion = JavaLanguageVersion.of(jvmToolchainVersion)
        vendor = JvmVendorSpec.JETBRAINS
    }.get().executablePath.asFile.absolutePath
    commandLine(java, "-Djava.awt.headless=true", "make-ico.java", logo.absolutePath, ico.get().asFile.absolutePath)
}

// The icon of the application that is packaged on Linux (the launcher's, and the one that the installation gives the menu entry) is the logo as it
// is, as on Windows, in one PNG of 256 pixels: the size of the folder of the icon theme it is installed in (`hicolor/256x256/apps`).
val linuxIconFile = layout.buildDirectory.file("icons/KaTTY.png")
val linuxIcon = tasks.register<Exec>("linuxIcon") {
    group = "build"
    description = "Makes the Linux icon (KaTTY.png, 256 pixels) of the packaged application from the logo."
    val logo = rootProject.file("logo.png")
    inputs.file(logo)
    inputs.file("make-png.java")
    outputs.file(linuxIconFile)
    // In a Java process of its own, without a screen, as `appIcon`.
    val java = javaToolchains.launcherFor {
        languageVersion = JavaLanguageVersion.of(jvmToolchainVersion)
        vendor = JvmVendorSpec.JETBRAINS
    }.get().executablePath.asFile.absolutePath
    commandLine(java, "-Djava.awt.headless=true", "make-png.java", logo.absolutePath, "256", linuxIconFile.get().asFile.absolutePath)
}

// Each system's icon only: the one of macOS is made with its own tools, which the others do not have.
tasks.withType<AbstractJPackageTask>().configureEach {
    dependsOn(
        when {
            buildsOnWindows -> windowsIcon
            buildsOnLinux -> linuxIcon
            else -> macIcon
        }
    )
}

// jsign, which signs the files of Windows (a jar that has what it needs in it), run in a Java process of its own: it is in Java, so it signs on an
// ARM64 machine as on an x64 one. The library that SignTool needs for Artifact Signing only exists for x64 and x86 and wants .NET 10 of the same
// processor, and Microsoft's action for it does not support Windows on ARM64 (running it emulated there was not tried).
val jsign = configurations.register("jsign") {
    description = "jsign, which signs the executables, the libraries and the installer of Windows."
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    jsign(libs.jsign)
}

// The Gradle properties that turn the signing of Windows on (in ~/.gradle/gradle.properties or given with -P): jsign's keystore, its alias, and its
// type, Azure Artifact Signing's by default (the keystore is the host of the account's endpoint, `neu.codesigning.azure.net`, the alias the account
// and its certificate profile, `kodein-signing/kodein`). The password, which is an access token of Azure for Artifact Signing, is read from the
// environment when the files are signed (`KATTY_WINDOWS_SIGNING_PASSWORD`), never from a property: it would be in the configuration cache.
val windowsSigningKeystore = providers.gradleProperty("katty.windows.signing.keystore")
val windowsSigningAlias = providers.gradleProperty("katty.windows.signing.alias")
val windowsSigningStoretype = providers.gradleProperty("katty.windows.signing.storetype").orElse("TRUSTEDSIGNING")
val signsForWindows = buildsOnWindows && windowsSigningKeystore.isPresent

// Signs files of Windows with jsign: the executables and the libraries that have no signature (one of Microsoft or JetBrains is kept), those of the
// jars too, which are written to the disk when they are loaded (libghostty-vt, JNA's jnidispatch: the jar is written again with them signed; not a
// signed jar, whose signature would no longer match, and none is), and the installers, which are signed again when they are asked again
// (`--replace`). Artifact Signing's certificates last three days, so jsign timestamps each signature (Microsoft's authority), which keeps it valid.
abstract class SignWindowsFiles : DefaultTask() {
    /** The files to sign, and the folders to look for them in, recursively. */
    @get:Internal
    abstract val targets: ConfigurableFileCollection

    @get:Classpath
    abstract val jsign: ConfigurableFileCollection

    @get:Internal
    abstract val storetype: Property<String>

    @get:Internal
    abstract val keystore: Property<String>

    @get:Internal
    abstract val alias: Property<String>

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun sign() {
        val keystore = keystore.orNull
            ?: throw GradleException("Signing for Windows needs the Gradle properties katty.windows.signing.keystore and katty.windows.signing.alias")
        if (System.getenv(PASSWORD_VARIABLE).isNullOrEmpty()) {
            throw GradleException("Signing for Windows needs the password of the keystore (an access token of Azure for Artifact Signing) in $PASSWORD_VARIABLE")
        }
        val all = targets.asFileTree.files
        val files = all.filter { file ->
            when (file.extension.lowercase()) {
                "msi" -> true
                "exe", "dll" -> isUnsignedPortableExecutable(file)
                else -> false
            }
        }
        val unpacked = Files.createTempDirectory("windows-libraries").toFile()
        try {
            // For each jar, its entries that are to sign, unpacked.
            val entries = all.filter { it.extension == "jar" }.associateWith { jar -> unsignedEntries(jar, File(unpacked, jar.name)) }.filterValues { it.isNotEmpty() }
            val signed = files + entries.values.flatMap { it.values }
            logger.lifecycle("Signing ${signed.size} files of Windows")
            if (signed.isEmpty()) return
            // Windows refused jsign's signature of the installer that jpackage makes (HashMismatch: the hash it computes is not jsign's), and
            // accepted it once Windows Installer had written the file again, without changing anything (measured; jsign's issue #169, about MSI
            // files that only verify once Orca or Windows Installer has rewritten them).
            files.filter { it.extension.lowercase() == "msi" }.forEach { msi ->
                exec.exec {
                    commandLine("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", REWRITE_MSI)
                    environment("KATTY_MSI", msi.absolutePath)
                }
            }
            // jpackage makes the launcher read-only, and jsign writes the signature in the file.
            signed.forEach { it.setWritable(true) }
            exec.javaexec {
                classpath(jsign)
                mainClass = "net.jsign.JsignCLI"
                args("--storetype", storetype.get(), "--keystore", keystore, "--alias", alias.get(), "--storepass", "env:$PASSWORD_VARIABLE")
                // What Windows shows of the program that is signed (the publisher is the certificate's).
                args("--name", "KaTTY", "--url", "https://kodein-koders.com", "--replace")
                // In a file, rather than on a command line that could be too long for Windows, and in one run: each run asks the service again.
                val list = File(unpacked, "files.txt")
                list.writeText(signed.joinToString("\n") { it.absolutePath })
                args("@${list.absolutePath}")
            }
            entries.forEach { (jar, signedEntries) -> replaceEntries(jar, signedEntries) }
        } finally {
            unpacked.deleteRecursively()
        }
    }

    // The executables and libraries of a jar that have no signature, unpacked in a folder; none for a signed jar.
    private fun unsignedEntries(jar: File, folder: File): Map<String, File> = ZipFile(jar).use { zip ->
        if (zip.entries().asSequence().any { it.name.startsWith("META-INF/") && it.name.endsWith(".SF") }) return@use emptyMap<String, File>()
        zip.entries().asSequence()
            .filter { !it.isDirectory && it.name.substringAfterLast('.').lowercase() in setOf("dll", "exe") }
            .mapIndexed { index, entry ->
                val file = File(folder, "$index/${entry.name.substringAfterLast('/')}")
                file.parentFile.mkdirs()
                zip.getInputStream(entry).use { input -> file.outputStream().use { input.copyTo(it) } }
                entry.name to file
            }
            .filter { (_, file) -> isUnsignedPortableExecutable(file) }
            .toMap()
    }

    // Writes the jar again with the entries replaced, next to it, then moves it in its place.
    private fun replaceEntries(jar: File, replaced: Map<String, File>) {
        val written = File(jar.parentFile, "${jar.name}.signed")
        ZipFile(jar).use { zip ->
            ZipOutputStream(written.outputStream().buffered()).use { out ->
                for (entry in zip.entries()) {
                    out.putNextEntry(ZipEntry(entry.name).apply { time = entry.time })
                    val file = replaced[entry.name]
                    if (file != null) file.inputStream().use { it.copyTo(out) } else zip.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
        }
        Files.move(written.toPath(), jar.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private companion object {
        const val PASSWORD_VARIABLE = "KATTY_WINDOWS_SIGNING_PASSWORD"

        // Opens the installer named by KATTY_MSI with Windows Installer and commits it, which writes it again.
        const val REWRITE_MSI = "\$installer = New-Object -ComObject WindowsInstaller.Installer; " +
            "\$installer.OpenDatabase(\$env:KATTY_MSI, 1).Commit()"

        // Whether a file is a Windows executable or library (a PE file) with no Authenticode signature: the certificate table of its header (the
        // fifth data directory of its optional header) has no size. A file that is not a PE file is not one to sign.
        fun isUnsignedPortableExecutable(file: File): Boolean = RandomAccessFile(file, "r").use { pe ->
            fun u16(at: Long): Int = pe.run { seek(at); read() or (read() shl 8) }
            fun u32(at: Long): Long = u16(at).toLong() or (u16(at + 2).toLong() shl 16)
            if (pe.length() < 0x40 || u16(0) != 0x5A4D) return@use false
            val header = u32(0x3C)
            if (header + 24 > pe.length() || u32(header) != 0x4550L) return@use false
            val optional = header + 24
            val directories = when (u16(optional)) {
                0x10B -> optional + 96
                0x20B -> optional + 112
                else -> return@use false
            }
            val count = u32(directories - 4)
            count <= 4 || u32(directories + 4 * 8 + 4) == 0L
        }
    }
}

fun SignWindowsFiles.signer() {
    jsign.from(configurations.named("jsign"))
    storetype = windowsSigningStoretype
    keystore = windowsSigningKeystore
    alias = windowsSigningAlias
}

// The folder of the application that createDistributable makes, which the installer packages: Compose's packageMsi makes it again from the jars and
// the runtime otherwise, so the executable that is signed would not be the one that is installed.
val windowsAppImage = layout.buildDirectory.dir("compose/binaries/main/app/KaTTY")

// Signs what the installer installs: the launcher (KaTTY.exe), the libraries of the runtime and Skiko's, which have no signature (only Microsoft's
// runtime of C++ has one), and the ones of the jars (libghostty-vt, jnidispatch; pty4j's are JetBrains' and Microsoft's).
val signAppImage = tasks.register<SignWindowsFiles>("signAppImage") {
    group = "compose desktop"
    description = "Signs the executables and the libraries of the application that createDistributable makes, for Windows."
    dependsOn("createDistributable")
    outputs.upToDateWhen { false }
    targets.from(windowsAppImage)
    signer()
}

// The installer is made from the folder of the application, signed or not, so that the build that is tested is the one that is signed.
tasks.withType<AbstractJPackageTask>().matching { it.name == "packageMsi" }.configureEach {
    appImage.set(windowsAppImage)
    dependsOn(if (signsForWindows) signAppImage else tasks.named("createDistributable"))
}

val signMsi = tasks.register<SignWindowsFiles>("signMsi") {
    group = "compose desktop"
    description = "Signs the installer that packageMsi makes, and what it installs."
    dependsOn("packageMsi")
    outputs.upToDateWhen { false }
    targets.from(layout.buildDirectory.file("compose/binaries/main/msi/KaTTY-${project.version}.msi"))
    signer()
}

// The archive of Linux: the folder of the application that createDistributable makes, in a folder named after the version (two archives unpacked
// side by side are two folders), with the permissions of its files, which make its launcher and the runtime's helpers executable. The processor is
// the one that builds, which libghostty-vt and the runtime are for.
val linuxArchitecture = when (val arch = System.getProperty("os.arch")) {
    "aarch64", "arm64" -> "arm64"
    "amd64", "x86_64" -> "x64"
    else -> arch
}
tasks.register<Tar>("packageTarGz") {
    group = "compose desktop"
    description = "Packages the application that createDistributable makes in a tar.gz archive, for Linux."
    // A value of the task, not of the script, which the configuration cache cannot keep.
    val onLinux = buildsOnLinux
    onlyIf("jpackage only makes the application of the system it runs on") { onLinux }
    dependsOn("createDistributable")
    // Gradle writes every file of an archive as 0644 by default: the launcher and the helpers of the runtime would not run. What is executable
    // in the folder is 0755 in the archive, the rest 0644, whatever the umask of the machine that builds.
    eachFile {
        val executable = file.canExecute()
        permissions { unix(if (executable) "0755" else "0644") }
    }
    dirPermissions { unix("0755") }
    from(layout.buildDirectory.dir("compose/binaries/main/app/KaTTY")) { into("KaTTY-${project.version}") }
    archiveFileName = "KaTTY-${project.version}-linux-$linuxArchitecture.tar.gz"
    destinationDirectory = layout.buildDirectory.dir("compose/binaries/main/tar")
    compression = Compression.GZIP
    // The archive of a build is the same bytes whatever the times of its files, in an order that does not depend on the file system.
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// What macOS shows when a program that runs in a terminal asks for what it protects: it asks on behalf of KaTTY, and refuses without asking when
// KaTTY has no description for it (and no entitlement, for the ones that have one: entitlements.plist). The same as Ghostty's.
val usageDescriptions = mapOf(
    "NSAppleEventsUsageDescription" to "use AppleScript",
    "NSAudioCaptureUsageDescription" to "access your system's audio",
    "NSBluetoothAlwaysUsageDescription" to "use Bluetooth",
    "NSCalendarsUsageDescription" to "access your Calendar",
    "NSCameraUsageDescription" to "use the camera",
    "NSContactsUsageDescription" to "access your Contacts",
    "NSLocalNetworkUsageDescription" to "access the local network",
    "NSLocationUsageDescription" to "access your location information",
    "NSMicrophoneUsageDescription" to "use your microphone",
    "NSMotionUsageDescription" to "access motion data",
    "NSPhotoLibraryUsageDescription" to "access your Photo Library",
    "NSRemindersUsageDescription" to "access your reminders",
    "NSSpeechRecognitionUsageDescription" to "use speech recognition",
    "NSSystemAdministrationUsageDescription" to "use elevated privileges",
)

// The tests that do not run on Windows, and why: the others run there, their scripts with TestProgram of terminal's test fixtures, and their
// shell PowerShell where they need a real one (TestShells.kt).
val notOnWindows = mapOf(
    // Windows watches a tree whole (FILE_TREE): the watch of each folder is Linux's, and was not run in the Windows VM.
    "app.katty.terminals.GitTreeWatcherEachFolderTest" to "the watch of each folder of a tree, which only Linux uses",
    // The installation of Linux: POSIX permissions, symbolic links (a privilege on Windows) and the finisher's /bin/sh.
    "app.katty.update.LinuxInstallTest" to "the installation of Linux, its permissions, links and /bin/sh",
    "app.katty.update.LinuxUpdateTest" to "the updates of Linux, which unpack with tar and keep permissions and links",
    // The updates of macOS: its bundle and the tools that check and swap it (Windows has its own, WindowsInstallationTest).
    "app.katty.update.BundleSwapTest" to "macOS's renamex_np, and a finisher in sh",
    "app.katty.update.ManagedPreferencesTest" to "the managed preferences of macOS (CFPreferences)",
    "app.katty.update.RunningBundleTest" to "the paths of a bundle of macOS",
    "app.katty.update.UpdateVerifierTest" to "codesign, hdiutil and spctl of macOS",
    "app.katty.update.UpdaterTest.aNewerVersionIsDownloadedAndInstalledOnQuit" to "a bundle of macOS swapped by renamex_np",
    // Closing the console of ConPTY ends what is attached to it: no program of the run outlives it, as one in a group of its own that ignores the
    // hang-up does on a Unix system (measured: a program that TestProgram ran with `&` was gone 193 ms after the session was closed).
    "app.katty.terminals.RunTerminalsTest.aNewRunStartsOnceWhatTheOldOneStartedHasEnded" to "a program that outlives the hang-up, which a console has none of",
    // The program that has a terminal of Windows is a child of its shell, which is the first process of the terminal: a shell that a script starts
    // in its place is not the terminal's, and what it runs is not seen.
    "app.katty.terminals.AgentTrackerTest.theIdleRecordOfAnAgentThatEndedIsNotTheNextProgramsCard" to "a program run by a shell that is not the first process of its terminal",
)

val notOnLinux = mapOf(
    // The updates of macOS: Linux has its own (LinuxUpdateTest, LinuxInstallTest).
    "app.katty.update.BundleSwapTest" to "macOS's renamex_np on bundles",
    "app.katty.update.ManagedPreferencesTest" to "the managed preferences of macOS (CFPreferences, defaults)",
    "app.katty.update.RunningBundleTest" to "the paths of a bundle of macOS",
    "app.katty.update.UpdateVerifierTest" to "codesign, hdiutil and spctl of macOS",
    "app.katty.update.UpdaterTest.aNewerVersionIsDownloadedAndInstalledOnQuit" to "a bundle of macOS swapped by renamex_np",
)

tasks.test {
    // KATTY_TEST_PROGRAM=1 runs the scripts of the tests with TestProgram on a Unix system too (TestShell.kt): the tests run again when it changes.
    inputs.property("testProgram", providers.environmentVariable("KATTY_TEST_PROGRAM").orElse(""))
    // The FFM API is restricted: without this flag, the JVM warns on the first native call.
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    // The terminals take the user's $SHELL for their shell, and the tests that start `/bin/sh -c` take it for a program, which they cannot
    // where the shell is bash (a CI machine's): macOS's /bin/sh runs bash, and its process has that name. The default of macOS is zsh.
    environment("SHELL", "/bin/zsh")
    if (System.getProperty("os.name").startsWith("Windows")) {
        filter { notOnWindows.keys.forEach(::excludeTestsMatching) }
    }
    if (System.getProperty("os.name").startsWith("Linux")) {
        filter { notOnLinux.keys.forEach(::excludeTestsMatching) }
    }
}

// The Java heap of the application, which G1 otherwise keeps at what it once needed: it started at 1/64 of the memory of the machine (576 MB
// on 36 GB) and gave nothing back, so a KaTTY at rest kept 230 MB of heap for 85 to 140 MB used. A small initial heap, a collection every 15 s
// when nothing else made one (`G1PeriodicGCInterval`, which also gives back what is free), and at most 30 % of it free after a collection keep it
// near what is used: measured with 4 terminals, 120 MB of heap instead of 230, about 110 MB less in Activity Monitor, for a collection of a few
// milliseconds every 15 s at rest.
val heapJvmArgs = listOf("-Xms32m", "-XX:G1PeriodicGCInterval=15000", "-XX:MinHeapFreeRatio=10", "-XX:MaxHeapFreeRatio=30")

compose {
    desktop.application {
        mainClass = mainClassName

        // The run task starts the JVM that runs Gradle unless it is told which one: it has to be the toolchain's, which is the JetBrains Runtime.
        javaHome = javaToolchains.launcherFor {
            languageVersion = JavaLanguageVersion.of(jvmToolchainVersion)
            vendor = JvmVendorSpec.JETBRAINS
        }.get().metadata.installationPath.asFile.absolutePath

        // ghostty-vt calls the FFM API, and pty4j calls JNA: both are restricted, and the JVM warns on the
        // first native call without this flag.
        jvmArgs += "--enable-native-access=ALL-UNNAMED"
        // The run task's and the bundle's: Compose puts the application's JVM arguments in the bundle too.
        jvmArgs += heapJvmArgs

        nativeDistributions {
            // A disk image on macOS and an installer on Windows: each is made on its own system (`packageDistributionForCurrentOS`), for the
            // processor that builds, which is the one libghostty-vt is built for.
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi)
            packageName = "KaTTY"
            // The project's: macOS does not accept a version whose first number is 0, and an installer of Windows one whose numbers are over
            // 255, 255 and 65535.
            packageVersion = project.version.toString()
            description = "A terminal manager for coding agents"
            vendor = "Kodein Koders"
            // The FFM calls of ghostty-vt and the JNA calls of pty4j are restricted.
            jvmArgs += "--enable-native-access=ALL-UNNAMED"
            // Added to the modules that Compose puts in the runtime of the bundle (java.desktop and what it needs): the git status of the
            // terminals watches their working trees with all their folders, `ExtendedWatchEventModifier.FILE_TREE`, which is in jdk.unsupported.
            modules("jdk.unsupported")
            // The updates read their manifest and download the disk image with java.net.http's HttpClient.
            modules("java.net.http")
            // D-Bus on Linux (dbus-java): the user's id for the bus's EXTERNAL authentication is jdk.security.auth's `UnixSystem`, and the
            // credentials of the Unix domain socket are jdk.net's. Without them the bundle could not talk to the desktop (jdeps on its jars).
            modules("jdk.security.auth", "jdk.net")

            windows {
                // For the user who installs it, in their profile: no administrator is needed, and KaTTY keeps its files in theirs anyway.
                perUserInstall = true
                // An entry in the Start menu, with the name of the application and in no folder of its own.
                menu = true
                menuGroup = ""
                // What tells Windows that an installer of a later version is the same application, which it replaces: never change it.
                upgradeUuid = "3d7e1ec7-2d56-42a7-84d8-f6c04d427bb0"
                iconFile.set(layout.buildDirectory.file("icons/KaTTY.ico"))
            }

            linux {
                // jpackage puts it in the application's folder (`lib/KaTTY.png`), where the installation takes it for the menu entry.
                iconFile.set(linuxIconFile)
            }

            macOS {
                bundleID = "net.kodein.app.katty"
                dockName = "KaTTY"
                iconFile.set(layout.buildDirectory.file("icons/KaTTY.icns"))
                // The ones of the application, which runs the programs of the terminals. The runtime keeps Compose's, which are the JVM's.
                entitlementsFile.set(file("entitlements.plist"))
                infoPlist {
                    extraKeysRawXml = usageDescriptions.entries.joinToString("\n") { (key, what) ->
                        "<key>$key</key>\n<string>A program running in KaTTY would like to $what.</string>"
                    }
                }
            }
        }
    }
}
