package com.music.bitchord

import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.ui.OfflineRecoveryPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Local/Downloads reading zero after an update, a flavor switch or a
 * permission reset: the index must survive a permission-less refresh,
 * and the offline page must say which of unpermitted / unconfigured /
 * grant-lost it is looking at instead of showing a bare zero.
 */
class OfflineZeroRecoveryTest {

    @Test
    fun `permission-less refresh never persists the local index`() {
        // MediaStore leg needed but permission missing: no write.
        assertFalse(
            LocalMediaRepository.shouldPersistRefreshedIndex(
                hasPermission = false,
                mediaStoreLegNeeded = true,
                scanSucceeded = true,
            ),
        )
        // Failed scan: no write even with permission.
        assertFalse(
            LocalMediaRepository.shouldPersistRefreshedIndex(
                hasPermission = true,
                mediaStoreLegNeeded = true,
                scanSucceeded = false,
            ),
        )
        // Permitted successful scan writes, empty included: files
        // really deleted still leave the index.
        assertTrue(
            LocalMediaRepository.shouldPersistRefreshedIndex(
                hasPermission = true,
                mediaStoreLegNeeded = true,
                scanSucceeded = true,
            ),
        )
        // SAF-only refresh needs no media permission to write.
        assertTrue(
            LocalMediaRepository.shouldPersistRefreshedIndex(
                hasPermission = false,
                mediaStoreLegNeeded = false,
                scanSucceeded = true,
            ),
        )
    }

    @Test
    fun `permission banner shows only when permission hides something`() {
        assertTrue(
            OfflineRecoveryPolicy.needsAudioPermission(
                hasPermission = false, downloadsCount = 0, localCount = 0,
            ),
        )
        assertTrue(
            OfflineRecoveryPolicy.needsAudioPermission(
                hasPermission = false, downloadsCount = 57, localCount = 0,
            ),
        )
        // Both populated without permission (own rows + SAF): no ask.
        assertFalse(
            OfflineRecoveryPolicy.needsAudioPermission(
                hasPermission = false, downloadsCount = 57, localCount = 164,
            ),
        )
        assertFalse(
            OfflineRecoveryPolicy.needsAudioPermission(
                hasPermission = true, downloadsCount = 0, localCount = 0,
            ),
        )
    }

    @Test
    fun `local setup CTA only for unconfigured empty local`() {
        assertTrue(
            OfflineRecoveryPolicy.needsLocalSetup(
                hasPermission = true,
                scanAll = false,
                hasCustomOrSelected = false,
                localCount = 0,
            ),
        )
        // Permission missing is the banner's job, not setup's.
        assertFalse(
            OfflineRecoveryPolicy.needsLocalSetup(
                hasPermission = false,
                scanAll = false,
                hasCustomOrSelected = false,
                localCount = 0,
            ),
        )
        assertFalse(
            OfflineRecoveryPolicy.needsLocalSetup(
                hasPermission = true,
                scanAll = true,
                hasCustomOrSelected = false,
                localCount = 0,
            ),
        )
        assertFalse(
            OfflineRecoveryPolicy.needsLocalSetup(
                hasPermission = true,
                scanAll = false,
                hasCustomOrSelected = true,
                localCount = 0,
            ),
        )
        assertFalse(
            OfflineRecoveryPolicy.needsLocalSetup(
                hasPermission = true,
                scanAll = false,
                hasCustomOrSelected = false,
                localCount = 3,
            ),
        )
    }

    @Test
    fun `saf repick hint only when a grant is missing`() {
        assertTrue(OfflineRecoveryPolicy.needsSafRepick(1))
        assertFalse(OfflineRecoveryPolicy.needsSafRepick(0))
    }
}
