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
}
