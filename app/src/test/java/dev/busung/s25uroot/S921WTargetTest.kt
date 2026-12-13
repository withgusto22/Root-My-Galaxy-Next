package dev.busung.s25uroot

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class S921WTargetTest {
    private fun supportedDevice(
        model: String = S921WTarget.MODEL,
        device: String = S921WTarget.DEVICE,
        fingerprint: String = S921WTarget.FINGERPRINT,
        buildId: String = S921WTarget.BUILD_ID,
        kernel: String = "6.1.145-android14-11-33419968-abS921USQS6DZH3",
        abi: String = S921WTarget.ABI,
        android: String = S921WTarget.ANDROID_RELEASE,
        sdk: Int = S921WTarget.SDK,
    ) = DeviceSnapshot(
        manufacturer = "samsung",
        model = model,
        device = device,
        kernelRelease = kernel,
        kernelVersionInfo = "#1 SMP PREEMPT",
        machine = "aarch64",
        buildId = buildId,
        fingerprint = fingerprint,
        androidRelease = android,
        sdk = sdk,
        abi = abi,
        pageSize = 4096,
    )

    @Test
    fun acceptsOnlyTheVerifiedS921WBuild() {
        assertTrue(S921WTarget.inspect(supportedDevice()).supported)
    }

    @Test
    fun rejectsSiblingModel() {
        val result = S921WTarget.inspect(supportedDevice(model = "SM-S921U"))
        assertFalse(result.supported)
        assertTrue(result.failures.any { it.contains("Model must be") })
    }

    @Test
    fun rejectsDifferentFirmwareEvenWithSameModel() {
        val result = S921WTarget.inspect(
            supportedDevice(fingerprint = S921WTarget.FINGERPRINT.replace("DZH3", "DZF2")),
        )
        assertFalse(result.supported)
    }

    @Test
    fun rejectsDifferentKernelEvenWithSameKmi() {
        val result = S921WTarget.inspect(
            supportedDevice(kernel = "6.1.145-android14-11-33419969-abS921USQS6DZH3"),
        )
        assertFalse(result.supported)
        assertTrue(result.failures.any { it.contains("Kernel release") })
    }

    @Test
    fun rejectsWrongAbi() {
        assertFalse(S921WTarget.inspect(supportedDevice(abi = "armeabi-v7a")).supported)
    }
}
