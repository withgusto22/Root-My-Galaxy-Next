package dev.busung.s25uroot

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source-level regression checks for the persistent S921W resume state machine.
 *
 * The runner's transport and exploit state live on the device, so this test pins the two restart
 * invariants that must not be changed by an ordinary pause/resume refactor: a transient ADB failure
 * must not overwrite the persisted phase, and a same-boot ATTEMPTING resume must observe its saved
 * gate log rather than enter the branch that launches an attempt.
 */
class S921WRecoveryInvariantTest {

    @Test
    fun `transient transport pause preserves the saved procedure phase`() {
        val source = runnerSource()
        val pauseBlock = source.substringAfter(
            "// A transient ADB/wireless-debugging failure must not erase the run's remaining",
        ).substringBefore(
            "S921WRunStore.append(this@S921WRootService, \"Run paused without consuming another boot or attempt.\")",
        )

        assertTrue("the transient error branch should keep the run armed", pauseBlock.contains("S921WRunStore.setStatus("))
        assertTrue("the paused message should be visible", pauseBlock.contains("PAUSED —"))
        assertTrue(
            "the transient pause must not replace PHASE with PAUSED",
            !pauseBlock.contains("setStatus(this@S921WRootService,") ||
                !Regex("setStatus\\([\\s\\S]*?PAUSED[\\s\\S]*?,\\s*\"PAUSED\"").containsMatchIn(pauseBlock),
        )
    }

    @Test
    fun `same boot resume observes the saved attempt before any relaunch branch`() {
        val source = runnerSource()
        assertTrue(
            "resume must match the persisted attempt number",
            source.contains("state.phase == \"ATTEMPTING\" && attempt == state.attempt"),
        )
        assertTrue(
            "resume must reuse the saved gate log",
            source.contains("S921WRunStore.lastAttemptLog(this).ifBlank { \"$logDir/gate.txt\" }"),
        )

        val observeBranch = source.indexOf("if (recoveringAttempt) {")
        val elseBranch = source.indexOf("} else {", observeBranch)
        val launch = source.indexOf("session.shell(launch)", observeBranch)
        assertTrue("the recovery branch should exist", observeBranch >= 0)
        assertTrue("a separate fresh-attempt branch should follow recovery", elseBranch > observeBranch)
        assertTrue("the launch must remain exclusively after the recovery branch", launch > elseBranch)
    }

    private fun runnerSource(): String =
        listOf(
            File("src/main/java/dev/busung/s25uroot/S921WRootService.kt"),
            File("app/src/main/java/dev/busung/s25uroot/S921WRootService.kt"),
        ).firstOrNull(File::isFile)?.readText()
            ?: error("S921WRootService.kt was not found from ${File(".").absolutePath}")
}
