package dev.busung.s25uroot

/**
 * Hard allow-list for the one S921W firmware/kernel combination whose exploit path is documented
 * and verified in the companion s24-e1q-root repository.
 *
 * This is deliberately not a fuzzy profile: a nearby firmware, a sibling S24 model, or a kernel
 * with the same KMI is not evidence that the exploit's internal offsets remain valid.
 */
internal object S921WTarget {
    const val MODEL = "SM-S921W"
    const val DEVICE = "e1q"
    const val FINGERPRINT =
        "samsung/e1qcsx/e1q:16/BP4A.251205.006/S921WVLS6DZH3:user/release-keys"
    const val BUILD_ID = "BP4A.251205.006.S921WVLS6DZH3"
    const val KERNEL_PREFIX = "6.1.145-android14-11-33419968"
    const val KERNEL_BUILD_SUFFIX = "S921USQS6DZH3"
    const val ANDROID_RELEASE = "16"
    const val SDK = 36
    const val ABI = "arm64-v8a"
    const val KMI = "android14-6.1"

    data class Result(val supported: Boolean, val failures: List<String>)

    fun inspect(device: DeviceSnapshot): Result {
        val failures = buildList {
            if (!device.manufacturer.equals("samsung", ignoreCase = true)) {
                add("Manufacturer must be Samsung (found ${device.manufacturer}).")
            }
            if (device.model != MODEL) add("Model must be $MODEL (found ${device.model}).")
            if (device.device != DEVICE) add("Device codename must be $DEVICE (found ${device.device}).")
            if (device.fingerprint != FINGERPRINT) add("Firmware fingerprint does not match the verified build.")
            if (device.buildId != BUILD_ID) add("Build ID does not match $BUILD_ID (found ${device.buildId}).")
            if (device.androidRelease != ANDROID_RELEASE || device.sdk != SDK) {
                add("Android must be $ANDROID_RELEASE / API $SDK.")
            }
            if (!device.kernelRelease.startsWith(KERNEL_PREFIX) ||
                !device.kernelRelease.contains(KERNEL_BUILD_SUFFIX)
            ) {
                add("Kernel release does not match the verified S921WVLS6DZH3 kernel.")
            }
            if (device.kmi != KMI) add("Kernel KMI must be $KMI (found ${device.kmi ?: "unknown"}).")
            if (device.abi != ABI) add("Primary ABI must be $ABI (found ${device.abi}).")
        }
        return Result(failures.isEmpty(), failures)
    }

    fun requireSupported(device: DeviceSnapshot) {
        val result = inspect(device)
        require(result.supported) {
            "Unsupported device/build. No exploit was started.\n" + result.failures.joinToString("\n")
        }
    }
}
