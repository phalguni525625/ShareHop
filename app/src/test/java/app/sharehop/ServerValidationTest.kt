package app.sharehop

import app.sharehop.data.servers.ServerInput
import app.sharehop.data.servers.ServerValidation
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ServerValidationTest {
    private fun input(host: String = "192.168.1.100", share: String = "Public", port: Int = 445) = ServerInput(nickname = "", host = host, port = port, share = share)

    @Test fun acceptsIpAndHostnames() {
        assertNull(ServerValidation.validate(input()))
        assertNull(ServerValidation.validate(input(host = "nas.local")))
        assertNull(ServerValidation.validate(input(host = "fe80::1")))
    }
    @Test fun rejectsUrlsPathsAndBadPorts() {
        assertNotNull(ServerValidation.validate(input(host = "smb://nas/share")))
        assertNotNull(ServerValidation.validate(input(host = "nas/share")))
        assertNotNull(ServerValidation.validate(input(host = "")))
        assertNotNull(ServerValidation.validate(input(share = "a/b")))
        assertNotNull(ServerValidation.validate(input(share = " ")))
        assertNotNull(ServerValidation.validate(input(port = 0)))
        assertNotNull(ServerValidation.validate(input(port = 70000)))
    }
}
