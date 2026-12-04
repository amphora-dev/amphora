package app.amphora.sdk.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceInfoTest {
    @Test
    fun verifiedAdreno7xxAnd8xxAreSupported() {
        for (model in listOf(730, 735, 740, 750, 830, 840)) {
            assertEquals("Adreno $model", Support.Supported, device(adreno = model).support)
        }
    }

    @Test
    fun unverifiedAdreno7xxStayUntested() {
        for (model in listOf(710, 720, 725)) {
            assertTrue("Adreno $model", device(adreno = model).support is Support.Untested)
        }
    }

    @Test
    fun adreno6xxAndNonAdrenoAreUnsupported() {
        assertTrue(device(adreno = 660).support is Support.Unsupported)
        val mali = device(gpu = "Mali-G78", adreno = null).support
        assertTrue(mali is Support.Unsupported && "Mali-G78" in mali.reason)
        assertTrue(device(adreno = 830, abis = listOf("armeabi-v7a")).support is Support.Unsupported)
    }

    @Test
    fun parseAdrenoExtractsThreeDigitModel() {
        assertEquals(830, DeviceProbe.parseAdreno("Adreno (TM) 830"))
        assertEquals(735, DeviceProbe.parseAdreno("Adreno (TM) 735"))
        assertNull(DeviceProbe.parseAdreno("Mali-G78"))
    }

    private fun device(
        gpu: String? = "Adreno (TM) 830",
        adreno: Int? = 830,
        abis: List<String> = listOf("arm64-v8a"),
    ) = DeviceInfo(
        manufacturer = "Test",
        model = "Phone",
        soc = "SM8750",
        gpu = gpu,
        adreno = adreno,
        android = "15",
        sdk = 35,
        kernel = "6.6.0",
        pageSize = 4096L,
        totalRam = 8L * 1024 * 1024 * 1024,
        storageFree = 64L * 1024 * 1024 * 1024,
        storageTotal = 128L * 1024 * 1024 * 1024,
        abis = abis,
    )
}
