package com.dualdex

import android.content.res.Configuration
import com.dualdex.emulator.CoreOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EmulationSessionLifecycleTest {

    /** Records what a termination did, in order. */
    private class Teardown {
        val calls = mutableListOf<String>()
        fun run(owner: CoreOwner, token: Any, hasValidRom: Boolean = true): Boolean =
            EmulationSessionPolicy.terminate(
                coreOwner = owner,
                token = token,
                hasValidRom = hasValidRom,
                flushBatterySave = { calls += "flush" },
                stopPolling = { calls += "stopPolling" },
                cleanupCore = { calls += "cleanup" }
            )
    }

    // --- transitions 1-3: how onCreate is classified ---

    @Test
    fun freshLaunchInitializesTheCoreAndHandlesTheLaunchIntent() {
        val start = EmulationSessionPolicy.classifyStart(hasSavedState = false, sessionInitialized = false)
        assertEquals(SessionStart.FRESH_LAUNCH, start)
        assertEquals(
            EmulationSessionPolicy.StartPlan(initializeCore = true, handleLaunchIntent = true, restoreSavedRom = false),
            EmulationSessionPolicy.startPlan(start)
        )
    }

    @Test
    fun recreationWithSurvivingSessionRebindsWithoutReloadingAnything() {
        val start = EmulationSessionPolicy.classifyStart(hasSavedState = true, sessionInitialized = true)
        assertEquals(SessionStart.ACTIVITY_RECREATION, start)
        assertEquals(
            EmulationSessionPolicy.StartPlan(initializeCore = false, handleLaunchIntent = false, restoreSavedRom = false),
            EmulationSessionPolicy.startPlan(start)
        )
    }

    @Test
    fun survivingSessionWinsEvenWithoutSavedState() {
        assertEquals(
            SessionStart.ACTIVITY_RECREATION,
            EmulationSessionPolicy.classifyStart(hasSavedState = false, sessionInitialized = true)
        )
    }

    @Test
    fun processDeathReloadsTheCoreAndRestoresTheSavedRomInsteadOfTheLaunchIntent() {
        val start = EmulationSessionPolicy.classifyStart(hasSavedState = true, sessionInitialized = false)
        assertEquals(SessionStart.PROCESS_DEATH_RESTORE, start)
        assertEquals(
            EmulationSessionPolicy.StartPlan(initializeCore = true, handleLaunchIntent = false, restoreSavedRom = true),
            EmulationSessionPolicy.startPlan(start)
        )
    }

    @Test
    fun holderCountsAsInitializedOnceTheCoreLoadedOrTheLaunchWasHandled() {
        val fresh = EmulationSessionHolder()
        assertFalse(fresh.isInitialized)

        assertTrue(EmulationSessionHolder().apply { isCoreLoaded = true }.isInitialized)
        // A missing core must not make every recreation look like a fresh launch.
        assertTrue(EmulationSessionHolder().apply { hasHandledInitialLaunchIntent = true }.isInitialized)
    }

    @Test
    fun eachHolderHasItsOwnStableCoreOwnerToken() {
        val holder = EmulationSessionHolder()
        assertSame(holder.coreOwnerToken, holder.coreOwnerToken)
        assertNotSame(holder.coreOwnerToken, EmulationSessionHolder().coreOwnerToken)
    }

    // --- transition 2 vs 6: what a destroy is allowed to do ---

    @Test
    fun activityDestroyFlushesOnlyOnRecreationByTheOwnerWithAValidRom() {
        assertTrue(EmulationSessionPolicy.shouldFlushOnActivityDestroy(true, isCoreOwner = true, hasValidRom = true))
        assertFalse(EmulationSessionPolicy.shouldFlushOnActivityDestroy(true, isCoreOwner = false, hasValidRom = true))
        assertFalse(EmulationSessionPolicy.shouldFlushOnActivityDestroy(true, isCoreOwner = true, hasValidRom = false))
        // Permanent destroy: the holder's termination owns the flush.
        assertFalse(EmulationSessionPolicy.shouldFlushOnActivityDestroy(false, isCoreOwner = true, hasValidRom = true))
    }

    @Test
    fun coreOwnershipSurvivesRecreationAndIsReleasedOnlyAtTermination() {
        val owner = CoreOwner()
        val token = Any()
        // Fresh launch claims.
        owner.claim(token)

        // Recreation: the destroy path never terminates, and the new onCreate does not re-claim.
        val recreation = EmulationSessionPolicy.startPlan(
            EmulationSessionPolicy.classifyStart(hasSavedState = true, sessionInitialized = true)
        )
        assertFalse(recreation.initializeCore)
        assertTrue(owner.isOwner(token))

        // Permanent finish: onCleared terminates.
        val teardown = Teardown()
        assertTrue(teardown.run(owner, token))
        assertEquals(listOf("flush", "stopPolling", "cleanup"), teardown.calls)
        assertFalse(owner.isOwner(token))
    }

    @Test
    fun terminationWithoutAValidRomSkipsTheFlushButStillCleansUp() {
        val owner = CoreOwner()
        val token = Any()
        owner.claim(token)
        val teardown = Teardown()
        assertTrue(teardown.run(owner, token, hasValidRom = false))
        assertEquals(listOf("stopPolling", "cleanup"), teardown.calls)
    }

    @Test
    fun staleSessionTerminationNeverTouchesANewerSessionsCore() {
        val owner = CoreOwner()
        val stale = Any()
        val current = Any()
        owner.claim(stale)
        owner.claim(current)

        val teardown = Teardown()
        assertFalse(teardown.run(owner, stale))
        // It still stops its own poller, but neither flushes from nor cleans up the shared core.
        assertEquals(listOf("stopPolling"), teardown.calls)
        assertTrue(owner.isOwner(current))
    }

    @Test
    fun processDeathRestoreStartsFromAFreshHolderThatMustClaimAgain() {
        val owner = CoreOwner()
        val deadSessionToken = Any()
        owner.claim(deadSessionToken)
        Teardown().run(owner, deadSessionToken)

        val restored = EmulationSessionHolder()
        val plan = EmulationSessionPolicy.startPlan(
            EmulationSessionPolicy.classifyStart(hasSavedState = true, sessionInitialized = restored.isInitialized)
        )
        assertTrue(plan.initializeCore)
        assertTrue(plan.restoreSavedRom)
        owner.claim(restored.coreOwnerToken)
        assertTrue(owner.isOwner(restored.coreOwnerToken))
    }

    // --- transition 5: in-place configuration changes ---

    @Test
    fun densityChangeTriggersChromeRebuild() {
        val delta = ConfigChangeDelta.detect(
            oldDensityDpi = 420, newDensityDpi = 480,
            oldUiMode = Configuration.UI_MODE_NIGHT_NO, newUiMode = Configuration.UI_MODE_NIGHT_NO
        )
        assertEquals(ConfigChangeDelta(densityChanged = true, nightModeChanged = false), delta)
        assertTrue(delta.requiresChromeRebuild)
    }

    @Test
    fun nightModeChangeTriggersChromeRebuild() {
        val delta = ConfigChangeDelta.detect(
            oldDensityDpi = 420, newDensityDpi = 420,
            oldUiMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_NO,
            newUiMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES
        )
        assertEquals(ConfigChangeDelta(densityChanged = false, nightModeChanged = true), delta)
        assertTrue(delta.requiresChromeRebuild)
    }

    @Test
    fun orientationKeyboardAndSizeOnlyChangesDoNotRebuildChrome() {
        // Those changes leave densityDpi and the night bits as they were.
        val delta = ConfigChangeDelta.detect(
            oldDensityDpi = 420, newDensityDpi = 420,
            oldUiMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES,
            newUiMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES
        )
        assertEquals(ConfigChangeDelta(densityChanged = false, nightModeChanged = false), delta)
        assertFalse(delta.requiresChromeRebuild)
    }

    @Test
    fun nonNightUiModeBitsAreIgnored() {
        // Docking changes the UI-mode type bits only.
        val delta = ConfigChangeDelta.detect(
            oldDensityDpi = 420, newDensityDpi = 420,
            oldUiMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_NO,
            newUiMode = Configuration.UI_MODE_TYPE_DESK or Configuration.UI_MODE_NIGHT_NO
        )
        assertFalse(delta.requiresChromeRebuild)
    }

    @Test
    fun storedNightBitsCompareEqualToTheRawUiModeTheyCameFrom() {
        val raw = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES
        val stored = ConfigChangeDelta.nightBits(raw)
        assertEquals(Configuration.UI_MODE_NIGHT_YES, stored)
        assertFalse(ConfigChangeDelta.detect(420, 420, oldUiMode = stored, newUiMode = raw).requiresChromeRebuild)
    }
}
