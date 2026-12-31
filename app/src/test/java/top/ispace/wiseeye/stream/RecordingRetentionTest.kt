package top.ispace.wiseeye.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingRetentionTest {

    private val dayMs = 86_400_000L
    private val now = 1_800_000_000_000L

    private fun file(name: String, ageMs: Long, size: Long) =
        RecordingFile(path = "/recordings/$name", lastModifiedMs = now - ageMs, sizeBytes = size)

    @Test
    fun deletesOnlyFilesOlderThanRetentionDays() {
        val old = file("WiseEye_old.mp4", 8 * dayMs, 10)
        val keep = file("WiseEye_keep.mp4", 6 * dayMs, 10)
        val deleted = selectRecordingsToDelete(listOf(keep, old), now, maxAgeDays = 7, maxTotalBytes = 0)
        assertEquals(listOf(old), deleted)
    }

    @Test
    fun sizeCapDeletesOldestUntilWithinLimit() {
        val a = file("WiseEye_a.mp4", 3 * dayMs, 100)
        val b = file("WiseEye_b.mp4", 2 * dayMs, 200)
        val c = file("WiseEye_c.mp4", dayMs, 300)
        val deleted = selectRecordingsToDelete(listOf(c, a, b), now, maxAgeDays = 7, maxTotalBytes = 350)
        assertEquals(listOf(a, b), deleted)
        val remainingBytes = listOf(c).sumOf { it.sizeBytes }
        assertTrue(remainingBytes <= 350)
    }

    @Test
    fun ageAndSizePoliciesApplyTogether() {
        val expired = file("WiseEye_expired.mp4", 10 * dayMs, 500)
        val old = file("WiseEye_old.mp4", 3 * dayMs, 100)
        val newer = file("WiseEye_newer.mp4", dayMs, 100)
        val newest = file("WiseEye_newest.mp4", 0, 100)
        val deleted = selectRecordingsToDelete(
            listOf(newest, newer, old, expired), now, maxAgeDays = 7, maxTotalBytes = 250
        )
        // expired 先按天数删除；剩余 300 > 250，再删最旧的 old。
        assertEquals(listOf(expired, old), deleted)
        assertEquals(200, listOf(newer, newest).sumOf { it.sizeBytes })
    }

    @Test
    fun zeroOrNegativeLimitsDisableThatPolicy() {
        val a = file("WiseEye_a.mp4", 100 * dayMs, 100)
        val b = file("WiseEye_b.mp4", 0, 100)
        assertTrue(selectRecordingsToDelete(listOf(a, b), now, maxAgeDays = 0, maxTotalBytes = 0).isEmpty())
        assertEquals(listOf(a), selectRecordingsToDelete(listOf(a, b), now, maxAgeDays = 7, maxTotalBytes = 0))
        assertEquals(listOf(a), selectRecordingsToDelete(listOf(a, b), now, maxAgeDays = 0, maxTotalBytes = 100))
    }

    @Test
    fun onlyOurMp4FilesAreEligibleForCleanup() {
        assertTrue(isRecordingFileName("WiseEye_20261231_120000.mp4"))
        assertTrue(isRecordingFileName("WiseEye_20261231_120000_1.mp4"))
        assertFalse(isRecordingFileName("other.mp4"))
        assertFalse(isRecordingFileName("WiseEye_20261231_120000.tmp"))
        assertFalse(isRecordingFileName("WiseEye_notes.txt"))
    }
}
