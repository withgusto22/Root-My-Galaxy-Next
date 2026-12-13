package dev.busung.s25uroot

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dev.busung.s25uroot.ui.theme.RootMyGalaxyTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Dedicated launcher screen for the one supported S921W DZH3 temporary-root procedure. */
class S921WRootActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            RootMyGalaxyTheme(
                accentColor = AccentColor.Dynamic,
                themeMode = AppThemeMode.System,
            ) {
                S921WRootScreen()
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun S921WRootScreen() {
    val context = LocalContext.current
    val device = remember { runCatching { DeviceSnapshot.current() }.getOrNull() }
    val target = device?.let(S921WTarget::inspect)
    var runState by remember { mutableStateOf(S921WRunStore.snapshot(context)) }
    var paired by remember { mutableStateOf(AdbCredentialStore.hasStoredKey(context) && AppPreferences.adbPaired(context)) }
    var wirelessEnabled by remember { mutableStateOf(AdbPairing.isWirelessAdbEnabled(context)) }
    var secureSettingsGranted by remember {
        mutableStateOf(
            context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var showStartConfirmation by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            runState = S921WRunStore.snapshot(context)
            paired = AdbCredentialStore.hasStoredKey(context) && AppPreferences.adbPaired(context)
            wirelessEnabled = AdbPairing.isWirelessAdbEnabled(context)
            secureSettingsGranted =
                context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
                    PackageManager.PERMISSION_GRANTED
            delay(800)
        }
    }

    val supported = target?.supported == true
    val canStart = supported && paired && (wirelessEnabled || secureSettingsGranted)
    val active = runState.armed

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            "Galaxy S24 · SM-S921W",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "Temporary KernelSU root · S921WVLS6DZH3 only",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Device preflight", style = MaterialTheme.typography.titleMedium)
                Text("Model: ${device?.model ?: "unavailable"}")
                Text("Build: ${device?.buildId ?: "unavailable"}")
                Text("Kernel: ${device?.kernelRelease ?: "unavailable"}", style = MaterialTheme.typography.bodySmall)
                Text("KMI: ${device?.kmi ?: "unknown"} · ABI: ${device?.abi ?: "unknown"}")
                if (supported) {
                    Text("Exact target match", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                } else {
                    Text("Unsupported build — exploit actions are disabled.", color = MaterialTheme.colorScheme.error)
                    target?.failures?.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                    if (target == null) Text("Device properties could not be read.")
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Wireless ADB transport", style = MaterialTheme.typography.titleMedium)
                Text("Pair this app once using Android Developer options. The runner reconnects to the saved pairing after each reboot.")
                Text(
                    "Pairing: ${if (paired) "saved" else "required"} · Wireless debugging: ${if (wirelessEnabled) "on" else "off"}",
                    color = if (paired && wirelessEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!wirelessEnabled && !secureSettingsGranted) {
                    Text(
                        "Turn on Wireless debugging manually in Developer options before starting. If Android turns it off after a reboot, enable it again and tap Resume.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else if (!secureSettingsGranted) {
                    Text(
                        "Wireless debugging is on. The app can use it now; if Android turns it off after a reboot, you will need to enable it manually before resuming.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                AppActionButton(
                    AppAction(
                        label = if (paired) R.string.s921w_repair_wireless_adb else R.string.s921w_pair_wireless_adb,
                        role = AppActionRole.Priority,
                        onClick = {
                            context.startActivity(AdbPairingSetupActivity.pairingIntent(context, forceRepair = paired))
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Run status", style = MaterialTheme.typography.titleMedium)
                Text(runState.status, fontWeight = FontWeight.SemiBold)
                if (runState.boot > 0) Text("Boot ${runState.boot}/8 · Attempt ${runState.attempt}/10 · Consecutive dead attempts ${runState.deadAttempts}/3")
                if (active) {
                    AppActionButton(
                        AppAction(
                            label = R.string.s921w_stop_future_attempts,
                            role = AppActionRole.Destructive,
                            onClick = {
                                context.startService(
                                    Intent(context, S921WRootService::class.java)
                                        .setAction(S921WRootService.ACTION_STOP),
                                )
                            },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "Stop takes effect after the current bounded attempt. It does not kill an exploit process whose lifetime cannot be confirmed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    AppActionButton(
                        AppAction(
                            label = R.string.s921w_resume_reconnect,
                            role = AppActionRole.Priority,
                            enabled = paired && (wirelessEnabled || secureSettingsGranted),
                            onClick = { S921WRootService.start(context) },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else if (runState.phase == "COMPLETE") {
                    Text("KernelSU verification passed for this boot. Root is temporary and will disappear at reboot.")
                } else if (runState.phase == "FAILED") {
                    Text("The previous run ended. Read the log before starting another run.")
                    AppActionButton(
                        AppAction(
                            label = R.string.s921w_start_new_run,
                            role = AppActionRole.Priority,
                            enabled = canStart,
                            onClick = { showStartConfirmation = true },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    AppActionButton(
                        AppAction(
                            label = R.string.s921w_run_root,
                            role = AppActionRole.Priority,
                            enabled = canStart,
                            onClick = { showStartConfirmation = true },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Procedure limits", style = MaterialTheme.typography.titleMedium)
                Text("Maximum 8 boots × 10 exploit attempts per boot. After 3 consecutive dead attempts, it moves to the next boot early.")
                Text("Each exploit attempt uses the S24-specific preload and helper. KernelSU is loaded through the DEFEX bind-mount path with allow-shell enabled.")
                Text("The app never starts an exploit just by opening. The initial run needs this button; saved state resumes only after a requested reboot.")
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Run log", style = MaterialTheme.typography.titleMedium)
                Text(
                    runState.log.ifBlank { "No run has been started." },
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    if (showStartConfirmation) {
        AlertDialog(
            onDismissRequest = { showStartConfirmation = false },
            title = { Text("Start the S921W root procedure?") },
            text = {
                Text(
                    "This procedure may reboot the phone up to 8 times and make up to 80 exploit attempts. " +
                        "The first reboot starts the original boot-settle sequence. Keep the phone powered. " +
                        "Wireless ADB must remain paired and available after each reboot. No partition is flashed, " +
                        "but a failed exploit or unexpected reboot can interrupt the phone. Root is temporary.",
                )
            },
            confirmButton = {
                AppDialogActions(
                    actions = listOf(
                        AppAction(
                            label = R.string.s921w_start_bounded_run,
                            role = AppActionRole.Priority,
                            onClick = {
                                showStartConfirmation = false
                                S921WRunStore.arm(context)
                                S921WRootService.start(context)
                            },
                        ),
                        AppAction(
                            label = R.string.action_cancel,
                            role = AppActionRole.Standard,
                            onClick = { showStartConfirmation = false },
                        ),
                    ),
                )
            },
        )
    }
}
