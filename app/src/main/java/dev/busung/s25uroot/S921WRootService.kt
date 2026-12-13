package dev.busung.s25uroot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Persistent, bounded run record for the single supported S921W path.
 *
 * Commit writes are synchronous because the next thing after several of them is a device reboot.
 * The run is armed only by the explicit button in S921WRootActivity and remains armed only while
 * the bounded boot/attempt budget has work left.
 */
internal object S921WRunStore {
    private const val PREFS = "s921w_root_run"
    private const val ARMED = "armed"
    private const val STOP = "stop_after_attempt"
    private const val STATUS = "status"
    private const val PHASE = "phase"
    private const val BOOT = "boot"
    private const val ATTEMPT = "attempt"
    private const val DEAD = "dead"
    private const val LOG = "log"
    private const val ORIGINAL_ADB = "original_adb"
    private const val LAST_BOOT_ID = "last_boot_id"
    private const val EXPECTED_REBOOT = "expected_reboot"
    private const val LAST_ATTEMPT_LOG = "last_attempt_log"

    data class Snapshot(
        val armed: Boolean,
        val stopRequested: Boolean,
        val status: String,
        val phase: String,
        val boot: Int,
        val attempt: Int,
        val deadAttempts: Int,
        val log: String,
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun arm(context: Context) {
        prefs(context).edit()
            .putBoolean(ARMED, true)
            .putBoolean(STOP, false)
            .putBoolean(ORIGINAL_ADB, AdbPairing.isWirelessAdbEnabled(context))
            .putString(STATUS, "Armed — preparing first reboot")
            .putString(PHASE, "PREPARING")
            .putInt(BOOT, 0)
            .putInt(ATTEMPT, 0)
            .putInt(DEAD, 0)
            .putString(LOG, "")
            .putString(LAST_BOOT_ID, "")
            .putBoolean(EXPECTED_REBOOT, false)
            .putString(LAST_ATTEMPT_LOG, "")
            .commit()
        append(context, "Run armed by the user. Budget: 8 boots maximum, 10 attempts per boot.")
    }

    fun snapshot(context: Context): Snapshot {
        val p = prefs(context)
        return Snapshot(
            armed = p.getBoolean(ARMED, false),
            stopRequested = p.getBoolean(STOP, false),
            status = p.getString(STATUS, "Idle").orEmpty(),
            phase = p.getString(PHASE, "IDLE").orEmpty(),
            boot = p.getInt(BOOT, 0),
            attempt = p.getInt(ATTEMPT, 0),
            deadAttempts = p.getInt(DEAD, 0),
            log = p.getString(LOG, "").orEmpty(),
        )
    }

    fun isArmed(context: Context): Boolean = prefs(context).getBoolean(ARMED, false)

    fun requestStop(context: Context) {
        prefs(context).edit()
            .putBoolean(STOP, true)
            .putString(STATUS, "Stopping after the current bounded attempt")
            .commit()
        append(context, "Stop requested. The in-flight exploit attempt is allowed to finish; no later attempt or reboot will be started.")
    }

    fun stopRequested(context: Context): Boolean = prefs(context).getBoolean(STOP, false)

    fun setStatus(context: Context, status: String, phase: String? = null) {
        val edit = prefs(context).edit().putString(STATUS, status)
        if (phase != null) edit.putString(PHASE, phase)
        edit.commit()
    }

    fun setBoot(context: Context, boot: Int) {
        prefs(context).edit()
            .putInt(BOOT, boot)
            .putInt(ATTEMPT, 0)
            .putInt(DEAD, 0)
            .putBoolean(EXPECTED_REBOOT, true)
            .putString(PHASE, "WAITING_REBOOT")
            .commit()
    }

    fun beginBoot(context: Context, bootId: String) {
        prefs(context).edit()
            .putString(LAST_BOOT_ID, bootId)
            .putBoolean(EXPECTED_REBOOT, false)
            .putInt(ATTEMPT, 0)
            .putInt(DEAD, 0)
            .putString(PHASE, "WAITING_SETTLE")
            .putString(STATUS, "Boot ${snapshot(context).boot}/8 — waiting for Android to settle")
            .commit()
    }

    fun beginAttempt(context: Context, attempt: Int, logPath: String) {
        prefs(context).edit()
            .putInt(ATTEMPT, attempt)
            .putString(LAST_ATTEMPT_LOG, logPath)
            .putString(PHASE, "ATTEMPTING")
            .putString(STATUS, "Boot ${snapshot(context).boot}/8 — exploit attempt $attempt/10")
            .commit()
    }

    fun setDeadAttempts(context: Context, count: Int) {
        prefs(context).edit().putInt(DEAD, count).commit()
    }

    fun lastAttemptLog(context: Context): String =
        prefs(context).getString(LAST_ATTEMPT_LOG, "").orEmpty()

    fun append(context: Context, line: String) {
        synchronized(this) {
            val p = prefs(context)
            val stamp = DateFormat.format("HH:mm:ss", System.currentTimeMillis())
            val previous = p.getString(LOG, "").orEmpty()
            val next = (previous + "[$stamp] " + line.trimEnd() + "\n").takeLast(MAX_LOG_CHARS)
            p.edit().putString(LOG, next).commit()
        }
    }

    fun finish(context: Context, status: String, success: Boolean) {
        prefs(context).edit()
            .putBoolean(ARMED, false)
            .putBoolean(STOP, false)
            .putString(STATUS, status)
            .putString(PHASE, if (success) "COMPLETE" else "FAILED")
            .commit()
        append(context, status)
    }

    fun originalWirelessAdbEnabled(context: Context): Boolean =
        prefs(context).getBoolean(ORIGINAL_ADB, true)

    fun lastBootId(context: Context): String =
        prefs(context).getString(LAST_BOOT_ID, "").orEmpty()

    fun expectedReboot(context: Context): Boolean =
        prefs(context).getBoolean(EXPECTED_REBOOT, false)

    fun phase(context: Context): String =
        prefs(context).getString(PHASE, "IDLE").orEmpty()

    private const val MAX_LOG_CHARS = 48_000
}

/**
 * Implements the host script's bounded S921W procedure using the phone's already-paired wireless ADB.
 *
 * It never starts because the app was opened. The user arms it from the dedicated screen; after the
 * first explicit start, BOOT_COMPLETED resumes the saved state. All attempts and reboots are bounded
 * by the original 8-boot / 10-attempts-per-boot ceiling.
 */
class S921WRootService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var runJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var latestStartId: Int = 0

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent?.action == ACTION_STOP) {
            S921WRunStore.requestStop(this)
            if (runJob?.isActive != true) {
                S921WRunStore.finish(
                    this,
                    "Stopped before the next attempt or reboot.",
                    success = false,
                )
                restoreWirelessAdbIfNeeded()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            } else {
                updateNotification()
            }
            return START_NOT_STICKY
        }
        if (!S921WRunStore.isArmed(this)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (runJob?.isActive == true) return START_NOT_STICKY

        startForeground(NOTIFICATION_ID, notification())
        runJob = scope.launch {
            try {
                withContext(Dispatchers.IO) { runSavedProcedure() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                AppLog.error(AppLogTags.BOOT, "S921W root run paused or stopped", error)
                val reason = error.message ?: error.javaClass.simpleName
                val fatal = reason.startsWith("Unsupported device/build") ||
                    S921WRunStore.phase(this@S921WRootService) == "LOADING_KERNELSU"
                if (fatal) {
                    S921WRunStore.finish(
                        this@S921WRootService,
                        "FAILED safely: $reason",
                        success = false,
                    )
                    restoreWirelessAdbIfNeeded()
                } else {
                    // A transient ADB/wireless-debugging failure must not erase the run's remaining
                    // boot budget. It stays armed for an explicit Resume after pairing/transport is fixed.
                    S921WRunStore.setStatus(
                        this@S921WRootService,
                        "PAUSED — $reason. The bounded run remains armed; fix wireless ADB and tap Resume.",
                        "PAUSED",
                    )
                    S921WRunStore.append(this@S921WRootService, "Run paused without consuming another boot or attempt.")
                }
            } finally {
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(latestStartId)
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun runSavedProcedure() {
        S921WTarget.requireSupported(DeviceSnapshot.current())
        require(AdbCredentialStore.hasStoredKey(this) && AppPreferences.adbPaired(this)) {
            "Wireless ADB pairing is missing. Pair this app in Developer options, then start again."
        }

        val bootIndex = S921WRunStore.snapshot(this).boot
        val session = openPairedSession()
        try {
            requireShellIdentity(session)
            if (bootIndex == 0) {
                prepareFirstBoot(session)
                return
            }

            val bootId = readBootId(session)
            val phase = S921WRunStore.phase(this)
            val priorBootId = S921WRunStore.lastBootId(this)
            val rebootExpected = S921WRunStore.expectedReboot(this)
            if (rebootExpected && priorBootId == bootId) {
                S921WRunStore.setStatus(
                    this,
                    "Waiting for reboot. The phone is still on the previous boot; reboot manually to continue.",
                )
                S921WRunStore.append(this, "The planned reboot has not happened yet; no exploit attempt was started.")
                return
            }
            if (priorBootId != bootId) {
                if (!rebootExpected && priorBootId.isNotBlank()) {
                    // A reboot that happened during an attempt is still a boot consumed from the
                    // original 8-boot ceiling. Planned reboots have EXPECTED_REBOOT=true and were
                    // already counted before the reboot command was sent.
                    val consumedBoots = bootIndex + 1
                    if (consumedBoots > MAX_BOOTS) {
                        S921WRunStore.finish(
                            this,
                            "FAILED — an unexpected reboot exhausted the maximum of $MAX_BOOTS boots.",
                            success = false,
                        )
                        restoreWirelessAdbIfNeeded()
                        return
                    }
                    S921WRunStore.setBoot(this, consumedBoots)
                    S921WRunStore.append(this, "An unexpected reboot consumed a boot slot; continuing at boot $consumedBoots/$MAX_BOOTS.")
                }
                S921WRunStore.beginBoot(this, bootId)
            } else if (phase == "WAITING_SETTLE" || phase == "ATTEMPTING" || phase == "PAUSED") {
                S921WRunStore.append(this, "Resuming the saved state on the same boot.")
            }

            acquireWakeLock()
            waitForBootSettled(session)
            if (S921WRunStore.stopRequested(this)) {
                stopWithoutMoreAttempts()
                return
            }

            ensureAssets(session)
            val existingSu = session.shell("su -c id").output
            if (isRootId(existingSu) && verifyAlreadyLoadedKernelSu(session)) {
                S921WRunStore.append(this, "su -c id and /proc/modules already prove KernelSU is active; skipping the exploit.")
                finishVerified(session)
                return
            }

            val helperId = rootHelperId(session)
            if (isRootId(helperId)) {
                S921WRunStore.append(this, "S24 helper already has live bootstrap root on this boot.")
                installAndVerifyKernelSu(session)
                return
            }

            val state = S921WRunStore.snapshot(this)
            var attempt = if (state.phase == "ATTEMPTING") state.attempt else maxOf(1, state.attempt + 1)
            var dead = state.deadAttempts
            while (attempt <= MAX_ATTEMPTS) {
                if (S921WRunStore.stopRequested(this)) {
                    stopWithoutMoreAttempts()
                    return
                }

                val recoveringAttempt = state.phase == "ATTEMPTING" && attempt == state.attempt
                val logDir = "/data/local/tmp/solid/b${state.boot}a$attempt"
                val gateLog = if (recoveringAttempt) {
                    S921WRunStore.lastAttemptLog(this).ifBlank { "$logDir/gate.txt" }
                } else {
                    "$logDir/gate.txt"
                }
                if (recoveringAttempt) {
                    S921WRunStore.append(this, "Resuming observation of the already-started attempt $attempt; no second exploit process will be launched.")
                } else {
                    S921WRunStore.beginAttempt(this, attempt, gateLog)
                    S921WRunStore.append(this, "Starting exploit attempt $attempt/$MAX_ATTEMPTS on boot ${state.boot}/$MAX_BOOTS.")
                    val prepare = session.shell("mkdir -p $logDir && : > $gateLog")
                    check(prepare.exitCode == 0) { "Could not prepare the per-attempt log: ${prepare.output}" }

                    // This is the verified S24 command shape: one exploit attempt, the gate slot pinned to 0,
                    // the S24 root helper, and its matching preload. Do not substitute the app's generic helper.
                    val launch = "setsid sh -c 'EXPLOIT_ATTEMPTS=1 P0_GATE_SLOT_INDEX=0 " +
                        "CVE43499_ROOT_HELPER=$HELPER_PATH LD_PRELOAD=$PRELOAD_PATH " +
                        "nohup sleep 3600 > $gateLog 2>&1' </dev/null >/dev/null 2>&1 &"
                    session.shell(launch)
                }

                var rawLog = ""
                var previousLog = ""
                var markerSeen = false
                var poll = 0
                while (poll < ATTEMPT_POLLS) {
                    delay(ATTEMPT_POLL_MILLIS)
                    rawLog = session.shell("tail -c 3000 $gateLog 2>/dev/null").output
                    if (rawLog.isNotBlank() && rawLog != previousLog) {
                        S921WRunStore.append(this, "Attempt $attempt log: " + rawLog.takeLast(900).trim())
                        previousLog = rawLog
                    }
                    if (
                        rawLog.contains("exploit completed") ||
                        rawLog.contains("exploit failed") ||
                        rawLog.contains("refusing retry") ||
                        isRootId(rootHelperId(session))
                    ) {
                        markerSeen = true
                        break
                    }
                    poll++
                }

                val rootOutput = rootHelperId(session)
                if (isRootId(rootOutput)) {
                    S921WRunStore.append(this, "ROOT LIVE: S24 helper -c id -> $rootOutput")
                    installAndVerifyKernelSu(session)
                    return
                }

                val mismatchCount = session.shell(
                    "grep -c 'cfi misc_fops mismatch' $gateLog 2>/dev/null",
                ).output.trim().toIntOrNull() ?: 0
                dead = if (mismatchCount == 0) dead + 1 else 0
                S921WRunStore.setDeadAttempts(this, dead)
                S921WRunStore.append(
                    this,
                    "Attempt $attempt ended without root (marker=${if (markerSeen) "seen" else "timeout"}; consecutive dead attempts=$dead).",
                )

                if (S921WRunStore.stopRequested(this)) {
                    stopWithoutMoreAttempts()
                    return
                }
                if (dead >= DEAD_ATTEMPTS_BEFORE_REBOOT) {
                    S921WRunStore.append(this, "Three consecutive dead attempts; moving to the next boot.")
                    break
                }
                attempt++
            }

            scheduleNextBoot(session, state.boot)
        } finally {
            session.close()
            releaseWakeLock()
        }
    }

    private suspend fun prepareFirstBoot(session: WirelessAdbSession) {
        val alreadyRoot = session.shell("su -c id").output
        if (isRootId(alreadyRoot) && verifyAlreadyLoadedKernelSu(session)) {
            S921WRunStore.append(this, "su -c id and /proc/modules already prove KernelSU is active; no exploit or reboot needed.")
            finishVerified(session)
            return
        }

        ensureAssets(session)
        session.shell("rm -f /data/local/tmp/temp_su.sock; rm -rf /data/local/tmp/solid/old")
        val helperId = rootHelperId(session)
        if (isRootId(helperId)) {
            S921WRunStore.append(this, "Bootstrap root is already live; skipping the reboot/grind.")
            installAndVerifyKernelSu(session)
            return
        }

        S921WRunStore.setBoot(this, 1)
        S921WRunStore.append(this, "Assets staged and hash-verified. Starting the original procedure's first reboot.")
        requestReboot(session)
    }

    private suspend fun waitForBootSettled(session: WirelessAdbSession) {
        S921WRunStore.setStatus(this, "Waiting for Android boot completion", "WAITING_SETTLE")
        var complete = false
        for (poll in 0 until BOOT_COMPLETE_POLLS) {
            if (session.shell("getprop sys.boot_completed").output.trim() == "1") {
                complete = true
                break
            }
            delay(BOOT_POLL_MILLIS)
        }
        check(complete) { "Android did not report sys.boot_completed=1 within the boot wait window." }

        var uptime = 0L
        for (poll in 0 until UPTIME_POLLS) {
            uptime = session.shell("cut -d. -f1 /proc/uptime").output.trim().toLongOrNull() ?: 0L
            if (uptime >= MIN_BOOT_UPTIME_SECONDS) break
            delay(UPTIME_POLL_MILLIS)
        }
        check(uptime >= MIN_BOOT_UPTIME_SECONDS) {
            "Boot uptime did not reach $MIN_BOOT_UPTIME_SECONDS seconds; exploit was not started."
        }
        S921WRunStore.append(this, "Boot settled at uptime ${uptime}s (minimum ${MIN_BOOT_UPTIME_SECONDS}s).")
    }

    private suspend fun ensureAssets(session: WirelessAdbSession) {
        val assets = listOf(
            AssetSpec("s921w/cve-e1q-102-stable.so", PRELOAD_PATH, PRELOAD_MD5, false),
            AssetSpec("s921w/cve-2026-43499-root2", HELPER_PATH, HELPER_MD5, true),
            AssetSpec("s921w/ksud-candB", LOADER_SOURCE_PATH, LOADER_MD5, true),
        )
        for (asset in assets) {
            val local = extractAsset(asset.assetPath)
            val remoteMd5 = session.shell("md5sum ${asset.remotePath} 2>/dev/null")
                .output.trim().substringBefore(' ').lowercase()
            if (remoteMd5 != asset.md5) {
                S921WRunStore.append(this, "Staging ${asset.remotePath} (remote hash mismatch or missing).")
                session.push(local, asset.remotePath, executable = asset.executable)
            } else if (asset.executable) {
                session.shell("chmod 755 ${asset.remotePath}")
            }
            val verified = session.shell("md5sum ${asset.remotePath} 2>/dev/null")
                .output.trim().substringBefore(' ').lowercase()
            check(verified == asset.md5) {
                "Artifact integrity check failed for ${asset.remotePath}: expected ${asset.md5}, got $verified"
            }
        }
        S921WRunStore.append(this, "All three S24 assets are staged and MD5-verified.")
    }

    private fun extractAsset(assetPath: String): File {
        val safeName = assetPath.substringAfterLast('/')
        val destination = File(File(cacheDir, "s921w-assets"), safeName)
        if (destination.isFile && md5(destination) == expectedMd5ForAsset(assetPath)) return destination
        destination.parentFile?.mkdirs()
        assets.open(assetPath).use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        return destination
    }

    private fun expectedMd5ForAsset(assetPath: String): String = when (assetPath) {
        "s921w/cve-e1q-102-stable.so" -> PRELOAD_MD5
        "s921w/cve-2026-43499-root2" -> HELPER_MD5
        "s921w/ksud-candB" -> LOADER_MD5
        else -> error("Unknown S921W asset: $assetPath")
    }

    private fun md5(file: File): String {
        val digest = MessageDigest.getInstance("MD5")
        file.inputStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private suspend fun installAndVerifyKernelSu(session: WirelessAdbSession) {
        S921WRunStore.setStatus(this, "Installing the S921W KernelSU loader", "LOADING_KERNELSU")
        val helperId = rootHelperId(session)
        check(isRootId(helperId)) {
            "The S24 helper no longer reports live bootstrap root; refusing to continue."
        }

        val existingMd5 = session.shell("md5sum $KSUD_PATH 2>/dev/null")
            .output.trim().substringBefore(' ').lowercase()
        if (existingMd5 != LOADER_MD5) {
            val copyCommand =
                "mkdir -p /data/adb/ksu/bin; " +
                    "cp $LOADER_SOURCE_PATH $KSUD_PATH; " +
                    "chmod 755 $KSUD_PATH; chown 0:0 $KSUD_PATH; " +
                    "cp $KSUD_PATH /data/adb/ksu/bin/ksud; " +
                    "chmod 755 /data/adb/ksu/bin/ksud; md5sum $KSUD_PATH"
            val copied = session.shell("$HELPER_PATH -c '$copyCommand'")
            S921WRunStore.append(this, "KernelSU loader staging: ${copied.output.trim()}")
            val copiedMd5 = session.shell("md5sum $KSUD_PATH 2>/dev/null")
                .output.trim().substringBefore(' ').lowercase()
            check(copiedMd5 == LOADER_MD5) {
                "The installed /data/adb/ksud hash is wrong: expected $LOADER_MD5, got $copiedMd5"
            }
        } else {
            S921WRunStore.append(this, "Existing /data/adb/ksud matches the pinned S24 loader.")
        }

        val candidateOutput = session.shell(
            "for c in /system/bin/logcat /system/bin/atrace /system/bin/dumpstate /system/bin/abx2xml; do " +
                "test -e \$c && echo \$c && break; done",
        ).output.trim()
        val shadow = candidateOutput.lineSequence().firstOrNull { it.startsWith("/system/bin/") }
            ?: error("No DEFEX-compatible system binary is available to shadow.")
        S921WRunStore.append(this, "Using DEFEX system-path shadow: $shadow")

        val bindCommand = "mount --bind $KSUD_PATH $shadow; echo bind_rc=\$?; ls -la $shadow"
        val bind = session.shell("$HELPER_PATH -c '$bindCommand'")
        S921WRunStore.append(this, "DEFEX bind mount: ${bind.output.trim()}")
        check(bind.output.contains("bind_rc=0")) {
            "DEFEX bind-mount did not report success: ${bind.output.trim()}"
        }

        val loadCommand =
            "$shadow late-load --allow-shell --ephemeral --kmi ${S921WTarget.KMI} 2>&1 | tail -12"
        val loaded = session.runStreaming(
            command = "$HELPER_PATH -c '$loadCommand'",
            overallTimeoutMs = LOADER_TIMEOUT_MILLIS,
            stallTimeoutMs = LOADER_TIMEOUT_MILLIS,
        ) { chunk ->
            if (chunk.isNotBlank()) S921WRunStore.append(this, "KernelSU loader: ${chunk.trim()}")
        }
        S921WRunStore.append(this, "KernelSU late-load stream ended (diagnostic only): ${loaded.takeLast(2_000)}")

        // The loader's exit/output is not accepted as proof. Read the module list and su interface
        // separately, through the ADB shell, after the loader has returned.
        delay(8_000)
        val verified = waitForIndependentKernelSuProof(session)
        S921WRunStore.append(this, "Independent /proc/modules check: ${verified.moduleLine.ifBlank { "<kernelsu not listed>" }}")
        S921WRunStore.append(this, "Independent su -c id check: ${verified.suId.ifBlank { "<no output>" }}")
        S921WRunStore.append(this, "Independent SELinux-context check: ${verified.selinuxContext.ifBlank { "<expected context not seen>" }}")
        check(verified.moduleLine.isNotBlank()) { "KernelSU is absent from /proc/modules after late-load." }
        check(isRootId(verified.suId)) { "su -c id did not independently return uid=0(root)." }
        check(verified.selinuxContext.contains("u:r:ksu:s0")) {
            "su did not report the expected KernelSU SELinux context u:r:ksu:s0."
        }
        finishVerified(session)
    }

    private data class KernelSuProof(
        val moduleLine: String,
        val suId: String,
        val selinuxContext: String,
    )

    private suspend fun verifyAlreadyLoadedKernelSu(session: WirelessAdbSession): Boolean {
        val proof = waitForIndependentKernelSuProof(session, polls = 1)
        return proof.moduleLine.isNotBlank() &&
            isRootId(proof.suId) &&
            proof.selinuxContext.contains("u:r:ksu:s0")
    }

    private suspend fun waitForIndependentKernelSuProof(
        session: WirelessAdbSession,
        polls: Int = 5,
    ): KernelSuProof {
        var moduleLine = ""
        var suId = ""
        var context = ""
        for (poll in 0 until polls) {
            moduleLine = session.shell("grep -w kernelsu /proc/modules 2>/dev/null").output.trim()
            suId = session.shell("su -c id").output.trim()
            context = when {
                suId.contains("context=u:r:ksu:s0") -> "u:r:ksu:s0"
                else -> session.shell("su -c 'id -Z'").output.trim()
                    .lineSequence().firstOrNull { it.contains("u:r:ksu:s0") }.orEmpty()
            }
            if (moduleLine.isNotBlank() && isRootId(suId) && context.contains("u:r:ksu:s0")) break
            if (poll + 1 < polls) delay(2_000)
        }
        return KernelSuProof(moduleLine, suId, context)
    }

    private suspend fun finishVerified(session: WirelessAdbSession) {
        session.shell("su -c 'rm -f /data/local/tmp/temp_su.sock /data/local/tmp/su_temp.sock'")
        S921WRunStore.finish(
            this,
            "SUCCESS — KernelSU module, su uid=0 and u:r:ksu:s0 independently verified.",
            success = true,
        )
        S921WRunStore.append(this, "Wireless ADB session is no longer needed; restoring its original enabled/disabled state.")
        restoreWirelessAdbIfNeeded()
    }

    private suspend fun scheduleNextBoot(session: WirelessAdbSession, currentBoot: Int) {
        if (S921WRunStore.stopRequested(this)) {
            stopWithoutMoreAttempts()
            return
        }
        if (currentBoot >= MAX_BOOTS) {
            S921WRunStore.finish(
                this,
                "FAILED — no root after the maximum of $MAX_BOOTS boots × $MAX_ATTEMPTS attempts.",
                success = false,
            )
            restoreWirelessAdbIfNeeded()
            return
        }
        val nextBoot = currentBoot + 1
        S921WRunStore.setBoot(this, nextBoot)
        S921WRunStore.append(this, "No root on boot $currentBoot. The next bounded cycle is boot $nextBoot/$MAX_BOOTS.")
        requestReboot(session)
    }

    private suspend fun requestReboot(session: WirelessAdbSession) {
        val bootId = readBootId(session)
        S921WRunStore.prefsSetAwaitingReboot(this, bootId)
        S921WRunStore.append(this, "Requesting an Android reboot to start the next bounded boot cycle.")
        val result = runCatching { session.shell("reboot") }.getOrNull()
        if (result != null && result.exitCode != 0) {
            S921WRunStore.setStatus(
                this,
                "Reboot command was refused. The run remains armed; reboot manually to continue.",
                "WAITING_REBOOT",
            )
            S921WRunStore.append(this, "Shell reboot returned exit ${result.exitCode}: ${result.output}")
            return
        }
        S921WRunStore.setStatus(
            this,
            "Reboot command sent or ADB disconnected during restart. If the phone stays on, reboot manually; the saved run will resume after boot.",
            "WAITING_REBOOT",
        )
        S921WRunStore.append(this, "Reboot request handed to Android; the next exploit cycle waits for a new boot ID and BOOT_COMPLETED.")
    }

    private suspend fun openPairedSession(): WirelessAdbSession {
        var last: Throwable? = null
        repeat(3) { index ->
            try {
                S921WRunStore.setStatus(
                    this,
                    "Connecting to paired wireless ADB (attempt ${index + 1}/3)",
                )
                return WirelessAdbSession.open(this, portDiscoveryTimeoutMs = 30_000)
            } catch (error: Throwable) {
                last = error
                S921WRunStore.append(this, "Wireless ADB connection attempt ${index + 1}/3 failed: ${error.message}")
                delay(4_000)
            }
        }
        throw IllegalStateException(
            "Could not reconnect through the saved wireless-ADB pairing: ${last?.message ?: "unknown error"}",
            last,
        )
    }

    private suspend fun requireShellIdentity(session: WirelessAdbSession) {
        val id = session.shell("id").output
        check(id.contains("uid=2000") && id.contains("u:r:shell:s0")) {
            "Wireless ADB did not provide the expected Android shell identity: ${id.ifBlank { "<no output>" }}"
        }
    }

    private suspend fun readBootId(session: WirelessAdbSession): String {
        val id = session.shell("cat /proc/sys/kernel/random/boot_id").output.trim()
        check(id.matches(Regex("[0-9a-fA-F-]{36}"))) { "Could not read a valid kernel boot ID." }
        return id
    }

    private suspend fun rootHelperId(session: WirelessAdbSession): String =
        session.shell("$HELPER_PATH -c 'id'").output.trim()

    private fun isRootId(output: String): Boolean =
        Regex("uid=0(?:\\(root\\))?").containsMatchIn(output)

    private fun acquireWakeLock() {
        releaseWakeLock()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "S921WRoot:bounded-run")
            .apply { acquire(WAKELOCK_MAX_MILLIS) }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun stopWithoutMoreAttempts() {
        S921WRunStore.finish(
            this,
            "Stopped by user. No additional exploit attempt or reboot will be started.",
            success = false,
        )
        restoreWirelessAdbIfNeeded()
    }

    private fun restoreWirelessAdbIfNeeded() {
        if (S921WRunStore.originalWirelessAdbEnabled(this)) return
        runCatching {
            if (AdbPairing.isWirelessAdbEnabled(this)) {
                val disabled = AdbPairing.disableWirelessAdb(this)
                S921WRunStore.append(
                    this,
                    if (disabled) "Wireless debugging returned to its original OFF state."
                    else "Wireless debugging was originally OFF but Android refused to turn it off again.",
                )
            }
        }.onFailure {
            S921WRunStore.append(this, "Could not restore wireless-debugging state: ${it.message}")
        }
    }

    private fun ensureNotificationChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "S921W temporary root", NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            1,
            Intent(this, S921WRootActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            2,
            Intent(this, S921WRootService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("S921W temporary root")
            .setContentText(S921WRunStore.snapshot(this).status)
            .setStyle(NotificationCompat.BigTextStyle().bigText(S921WRunStore.snapshot(this).status))
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop after current attempt", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    companion object {
        const val ACTION_START = "dev.busung.s25uroot.action.S921W_START"
        const val ACTION_CONTINUE = "dev.busung.s25uroot.action.S921W_CONTINUE"
        const val ACTION_STOP = "dev.busung.s25uroot.action.S921W_STOP"

        private const val CHANNEL_ID = "s921w_root"
        private const val NOTIFICATION_ID = 921
        private const val MAX_BOOTS = 8
        private const val MAX_ATTEMPTS = 10
        private const val DEAD_ATTEMPTS_BEFORE_REBOOT = 3
        private const val MIN_BOOT_UPTIME_SECONDS = 130L
        private const val BOOT_COMPLETE_POLLS = 30
        private const val BOOT_POLL_MILLIS = 10_000L
        private const val UPTIME_POLLS = 40
        private const val UPTIME_POLL_MILLIS = 5_000L
        private const val ATTEMPT_POLLS = 12
        private const val ATTEMPT_POLL_MILLIS = 12_000L
        private const val LOADER_TIMEOUT_MILLIS = 300_000L
        private const val WAKELOCK_MAX_MILLIS = 35 * 60 * 1_000L

        private const val PRELOAD_PATH = "/data/local/tmp/cve-e1q-102-stable.so"
        private const val HELPER_PATH = "/data/local/tmp/cve-2026-43499-root2"
        private const val LOADER_SOURCE_PATH = "/data/local/tmp/ksud-candB"
        private const val KSUD_PATH = "/data/adb/ksud"

        private const val PRELOAD_MD5 = "0d241f8374a99edcbc88eb783b37e5f6"
        private const val HELPER_MD5 = "c9dd4c0cd7cfad24d2bcfa07d40621a7"
        private const val LOADER_MD5 = "939a2f454946baf9de4409d16c5a2180"

        private data class AssetSpec(
            val assetPath: String,
            val remotePath: String,
            val md5: String,
            val executable: Boolean,
        )

        fun start(context: Context) {
            androidx.core.content.ContextCompat.startForegroundService(
                context,
                Intent(context, S921WRootService::class.java).setAction(ACTION_START),
            )
        }

        fun continueAfterBoot(context: Context) {
            androidx.core.content.ContextCompat.startForegroundService(
                context,
                Intent(context, S921WRootService::class.java).setAction(ACTION_CONTINUE),
            )
        }
    }
}

/** A same-boot reboot marker setter kept with the persisted run-state implementation. */
private fun S921WRunStore.prefsSetAwaitingReboot(context: Context, bootId: String) {
    val prefs = context.getSharedPreferences("s921w_root_run", Context.MODE_PRIVATE)
    prefs.edit()
        .putString("last_boot_id", bootId)
        .putBoolean("expected_reboot", true)
        .putString("phase", "WAITING_REBOOT")
        .commit()
}
