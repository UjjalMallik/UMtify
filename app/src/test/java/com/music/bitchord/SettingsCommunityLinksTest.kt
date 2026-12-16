package com.music.bitchord

import com.music.bitchord.ui.screens.UMTIFY_DISCUSSION_GROUP_URL
import com.music.bitchord.ui.screens.UMTIFY_OFFICIAL_CHANNEL_URL
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsCommunityLinksTest {

    @Test
    fun `settings footer links are the official telegram destinations`() {
        assertEquals("https://t.me/umtify", UMTIFY_OFFICIAL_CHANNEL_URL)
        assertEquals("https://t.me/umtifydiscussion", UMTIFY_DISCUSSION_GROUP_URL)
    }
}
