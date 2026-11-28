package com.dualdex.emulator

import com.dualdex.emulator.storage.UserFacingErrorMapper
import com.dualdex.romhack.RomCompatibilityStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException

class SaveUserErrorTest {

    private fun assertNoRawTechnicalLeaks(message: String) {
        assertTrue("Message must be non-blank", message.isNotBlank())
        assertFalse("Must not contain Exception class names: $message", message.contains("Exception"))
        assertFalse("Must not contain java. prefix: $message", message.contains("java."))
        assertFalse("Must not contain android. prefix: $message", message.contains("android."))
        assertFalse("Must not leak content:// URI: $message", message.contains("content://"))
        assertFalse("Must not leak file:// URI: $message", message.contains("file://"))
        assertFalse("Must not leak /storage/ path: $message", message.contains("/storage/"))
        assertFalse("Must not leak /data/ path: $message", message.contains("/data/"))
    }

    @Test
    fun missingCore_returnsActionableMessage() {
        val msg = UserFacingErrorMapper.missingCore()
        assertNoRawTechnicalLeaks(msg)
        assertTrue(msg.contains("libmgba_libretro.so"))
        assertTrue(msg.contains("mGBA"))
    }

    @Test
    fun invalidBatterySave_explainsSizeMismatchClearly() {
        val mismatch = UserFacingErrorMapper.invalidBatterySave(expectedBytes = 131072, actualBytes = 65536)
        assertNoRawTechnicalLeaks(mismatch)
        assertTrue(mismatch.contains("128 KB"))
        assertTrue(mismatch.contains("64 KB"))

        val generic = UserFacingErrorMapper.invalidBatterySave()
        assertNoRawTechnicalLeaks(generic)
        assertTrue(generic.contains(".sav"))
    }

    @Test
    fun corruptOrIncompatibleSaveState_andHardcoreBlocked_returnClearMessages() {
        val corrupt = UserFacingErrorMapper.invalidOrIncompatibleSaveState("Slot 3", hardcoreBlocked = false)
        assertNoRawTechnicalLeaks(corrupt)
        assertTrue(corrupt.contains("Slot 3"))
        assertTrue(corrupt.contains("incompatible") || corrupt.contains("corrupt"))

        val hardcore = UserFacingErrorMapper.invalidOrIncompatibleSaveState("Quick Save", hardcoreBlocked = true)
        assertNoRawTechnicalLeaks(hardcore)
        assertTrue(hardcore.contains("Hardcore"))
    }

    @Test
    fun unsupportedAndUnverifiedRom_messagesAreHonestAndClean() {
        val unsupported = UserFacingErrorMapper.unsupportedOrUnverifiedRom(RomCompatibilityStatus.UNSUPPORTED)
        assertNoRawTechnicalLeaks(unsupported)
        assertTrue(unsupported.contains("live companion"))

        val unverified = UserFacingErrorMapper.unsupportedOrUnverifiedRom(
            RomCompatibilityStatus.RECOGNIZED_UNVERIFIED,
            "Pokemon Radical Red"
        )
        assertNoRawTechnicalLeaks(unverified)
        assertTrue(unverified.contains("Pokemon Radical Red"))
        assertTrue(unverified.contains("unverified"))

        assertEquals("", UserFacingErrorMapper.unsupportedOrUnverifiedRom(RomCompatibilityStatus.VERIFIED))
    }

    @Test
    fun revokedOrMissingSafUri_neverLeaksSecurityExceptionOrUri() {
        val secEx = SecurityException("Permission Denial: reading com.android.externalstorage.documents uri content://com.android.externalstorage.documents/tree/primary%3AROMs")
        val romMsg = UserFacingErrorMapper.fromThrowable(secEx, UserFacingErrorMapper.ErrorContext.ROM_OPEN)
        assertNoRawTechnicalLeaks(romMsg)
        assertEquals(RomUriPermissionManager.RECOVERY_MESSAGE, romMsg)

        val folderMsg = UserFacingErrorMapper.fromThrowable(secEx, UserFacingErrorMapper.ErrorContext.SAF_ACCESS)
        assertNoRawTechnicalLeaks(folderMsg)
        assertTrue(folderMsg.contains("folder"))

        val notFound = FileNotFoundException("/storage/emulated/0/DualDex/missing.sav (ENOENT)")
        val importMsg = UserFacingErrorMapper.fromThrowable(notFound, UserFacingErrorMapper.ErrorContext.BATTERY_SAVE_IMPORT)
        assertNoRawTechnicalLeaks(importMsg)
    }

    @Test
    fun romSwitchFailure_hidesRawExceptionMessages() {
        val rawFailure = SwitchResult.Failure(
            reason = "java.io.IOException: /data/user/0/com.dualdex/files/rom_cache/tmp: ENOSPC",
            isAccessError = false,
            cause = IOException("/data/user/0/com.dualdex/files/rom_cache/tmp: ENOSPC")
        )
        val mapped = UserFacingErrorMapper.forRomSwitchFailure(rawFailure)
        assertNoRawTechnicalLeaks(mapped)
        assertFalse(mapped.contains("ENOSPC"))

        val missingCoreMapped = UserFacingErrorMapper.forRomSwitchFailure(rawFailure, coreMissing = true)
        assertEquals(UserFacingErrorMapper.missingCore(), missingCoreMapped)
    }

    @Test
    fun operationAwareMapping_distinguishesLocalCacheAndNullStreams() {
        val localCacheMissing = SwitchResult.Failure(
            reason = "cache write error",
            isAccessError = false,
            cause = FileNotFoundException("/data/user/0/com.dualdex/files/rom_cache/incoming.tmp (ENOENT)")
        )
        val cacheMsg = UserFacingErrorMapper.forRomSwitchFailure(localCacheMissing)
        assertNoRawTechnicalLeaks(cacheMsg)
        assertEquals(UserFacingErrorMapper.romCacheWriteFailed(), cacheMsg)

        val nullRomStream = UserFacingErrorMapper.nullSourceStream(UserFacingErrorMapper.ErrorOperation.LOAD_ROM)
        val nullSaveStream = UserFacingErrorMapper.nullSourceStream(UserFacingErrorMapper.ErrorOperation.IMPORT_BATTERY_SAVE)
        assertEquals(UserFacingErrorMapper.revokedOrMissingSafUri(UserFacingErrorMapper.SafTarget.ROM), nullRomStream)
        assertEquals(UserFacingErrorMapper.invalidBatterySave(), nullSaveStream)

        val cacheFromThrowable = UserFacingErrorMapper.fromThrowable(
            FileNotFoundException("/data/user/0/com.dualdex/files/rom_cache/tmp"),
            UserFacingErrorMapper.ErrorOperation.LOAD_ROM,
            isLocalCachePath = true
        )
        assertEquals(UserFacingErrorMapper.romCacheWriteFailed(), cacheFromThrowable)

        val mirrorMsg = UserFacingErrorMapper.mirrorSyncFailed(syncedCount = 1, failedCount = 2)
        assertNoRawTechnicalLeaks(mirrorMsg)
        assertTrue(mirrorMsg.contains("mirror folder"))
    }

    @Test
    fun sanitizeUserMessage_rejectsTechnicalOrLeakyStrings() {
        val fallback = "Something went wrong."
        assertEquals(
            fallback,
            UserFacingErrorMapper.sanitizeUserMessage(
                "SecurityException reading content://com.example/doc/1",
                fallback
            )
        )
        assertEquals(
            fallback,
            UserFacingErrorMapper.sanitizeUserMessage(
                "Failed at /storage/emulated/0/file.sav",
                fallback
            )
        )
        assertEquals(
            "Save slot 1 is empty.",
            UserFacingErrorMapper.sanitizeUserMessage("Save slot 1 is empty.", fallback)
        )
    }
}
