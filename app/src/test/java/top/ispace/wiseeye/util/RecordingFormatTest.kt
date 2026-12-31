package top.ispace.wiseeye.util

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class RecordingFormatTest {

    @Test
    fun csdNalGetsFourByteStartCode() {
        val nal = byteArrayOf(0x67, 0x42)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x67, 0x42), H264Utils.withStartCode(nal))
    }
}
