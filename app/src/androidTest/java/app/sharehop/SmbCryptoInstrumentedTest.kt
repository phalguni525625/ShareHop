package app.sharehop

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.sharehop.smb.SmbCryptoProbe
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device check for the biggest SMB-on-Android risk: does SMBJ's BouncyCastle usage (MD4, HMAC, AES-CMAC, AES-GCM/CCM...)
 * work with the crypto classes available inside the app process? Run on a real device/emulator:
 *   ./gradlew :app:connectedDebugAndroidTest --tests '*SmbCryptoInstrumentedTest*'
 */
@RunWith(AndroidJUnit4::class)
class SmbCryptoInstrumentedTest {
    @Test fun everyAlgorithmSmbjNeedsWorksOnThisDevice() {
        val results = SmbCryptoProbe.run()
        results.forEach { android.util.Log.i("SmbCryptoProbe", "${if (it.ok) "OK  " else "FAIL"} ${it.name} ${it.error ?: ""}") }
        val failed = results.filter { !it.ok }
        assertTrue("SMBJ crypto unavailable on this device: $failed", failed.isEmpty())
    }
}
