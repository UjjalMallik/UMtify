package com.music.bitchord

import com.music.bitchord.download.DownloadFormatOption
import com.music.bitchord.ui.components.downloadFormatRows
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The download format sheet's rows: unique LazyColumn keys whatever a
 * cached or merged progressive snapshot hands it, workable formats first
 * and failed ones last, with the sheet itself left standing while rows
 * update in place.
 */
class DownloadFormatRowsTest {

    private fun option(id: String) = DownloadFormatOption(
        id = id,
        label = id,
        codec = "flac",
        formattedSize = "1 MB",
        streamUrl = "https://example.invalid/$id",
        fileExtension = "flac",
        isLossless = true,
    )

    @Test
    fun `duplicate ids collapse to one row each`() {
        val rows = downloadFormatRows(
            formats = listOf(option("a"), option("b"), option("a"), option("b"), option("c")),
            failedFormatIds = emptySet(),
        )
        assertEquals(listOf("a", "b", "c"), rows.map { it.id })
        assertEquals(rows.size, rows.map { it.id }.toSet().size)
    }

    @Test
    fun `failed formats sort last without dropping rows`() {
        val rows = downloadFormatRows(
            formats = listOf(option("failed"), option("ok1"), option("ok2")),
            failedFormatIds = setOf("failed"),
        )
        assertEquals(listOf("ok1", "ok2", "failed"), rows.map { it.id })
    }

    @Test
    fun `progressive snapshots keep earlier rows and unique keys`() {
        val first = downloadFormatRows(listOf(option("flac")), emptySet())
        val second = downloadFormatRows(
            listOf(option("flac"), option("opus"), option("flac")),
            emptySet(),
        )
        assertEquals(listOf("flac"), first.map { it.id })
        assertEquals(listOf("flac", "opus"), second.map { it.id })
    }

    @Test
    fun `empty snapshot stays empty`() {
        assertEquals(emptyList<String>(), downloadFormatRows(emptyList(), emptySet()).map { it.id })
    }
}
