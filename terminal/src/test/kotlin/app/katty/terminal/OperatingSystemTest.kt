package app.katty.terminal

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OperatingSystemTest {
    @Test
    fun theShellOfAUserIsTheLastFieldOfItsPasswdLine() {
        val passwd = Files.createTempFile("katty-passwd", "")
        try {
            Files.writeString(passwd, "root:x:0:0:root:/root:/bin/bash\nme:x:1000:1000:Me,,,:/home/me:/usr/bin/fish\nnobody:x:65534:65534::/:\n")

            assertEquals("/usr/bin/fish", passwdShell("me", passwd))
            assertNull(passwdShell("nobody", passwd), "No shell")
            assertNull(passwdShell("someone", passwd), "No such user")
        } finally {
            Files.delete(passwd)
        }
    }

    @Test
    fun theProgramsDoNotInheritWhatTheLauncherAddedToTheEnvironment() {
        val launcher = "/home/me/.local/share/KaTTY-app/bin/KaTTY"
        // What the launcher of jpackage made of no LD_LIBRARY_PATH (measured): none again, and its key goes.
        val none = mutableMapOf("_JPACKAGE_LAUNCHER" to "0", "LD_LIBRARY_PATH" to ":/home/me/.local/share/KaTTY-app/lib/app", "PATH" to "/usr/bin")
        withoutLauncherVariables(none, launcher)
        assertEquals(mapOf("PATH" to "/usr/bin"), none)

        // The user's own folders stay, in their order.
        val some = mutableMapOf("_JPACKAGE_LAUNCHER" to "3041911797985231867", "LD_LIBRARY_PATH" to "/opt/a:/opt/b:/home/me/.local/share/KaTTY-app/lib/app")
        withoutLauncherVariables(some, launcher)
        assertEquals(mapOf("LD_LIBRARY_PATH" to "/opt/a:/opt/b"), some)

        // Without a launcher (Gradle, a jar), the path is the user's.
        val unpackaged = mutableMapOf("LD_LIBRARY_PATH" to "/opt/a")
        withoutLauncherVariables(unpackaged, null)
        assertEquals(mapOf("LD_LIBRARY_PATH" to "/opt/a"), unpackaged)
    }
}
