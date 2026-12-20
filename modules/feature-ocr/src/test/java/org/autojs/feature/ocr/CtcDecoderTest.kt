package org.autojs.feature.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CtcDecoderTest {

    private val keys = listOf("a", "b", "c") // classes: 0=blank, 1=a, 2=b, 3=c

    /** Builds a [T, 4] logit output whose argmax path is [path]. */
    private fun logitsFor(path: List<Int>, numClasses: Int = 4): FloatArray {
        val out = FloatArray(path.size * numClasses) { -10f }
        path.forEachIndexed { t, cls -> out[t * numClasses + cls] = 10f }
        return out
    }

    @Test
    fun `collapses repeats and drops blanks`() {
        val decoded = CtcDecoder.decode(logitsFor(listOf(1, 1, 0, 2, 2, 3)), 6, 4, keys)
        assertEquals("abc", decoded.text)
        assertEquals(listOf(1, 2, 3), decoded.tokenIndices)
        assertTrue(decoded.confidence > 0.99f)
    }

    @Test
    fun `blank-separated repeat is kept twice`() {
        val decoded = CtcDecoder.decode(logitsFor(listOf(1, 0, 1)), 3, 4, keys)
        assertEquals("aa", decoded.text)
    }

    @Test
    fun `all blank decodes to empty with zero confidence`() {
        val decoded = CtcDecoder.decode(logitsFor(listOf(0, 0, 0)), 3, 4, keys)
        assertEquals("", decoded.text)
        assertEquals(0f, decoded.confidence)
    }

    @Test
    fun `trailing space class of keys plus two conversions`() {
        // numClasses = keys.size + 2: class 4 is the appended space.
        val decoded = CtcDecoder.decode(logitsFor(listOf(1, 4, 2), numClasses = 5), 3, 5, keys)
        assertEquals("a b", decoded.text)
    }

    @Test
    fun `probability input is not softmaxed again`() {
        val probs = floatArrayOf(0.1f, 0.8f, 0.05f, 0.05f)
        val decoded = CtcDecoder.decode(probs, 1, 4, keys, inputIsProbability = true)
        assertEquals("a", decoded.text)
        assertEquals(0.8f, decoded.confidence, 1e-6f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `class count mismatch with dictionary is rejected`() {
        CtcDecoder.decode(FloatArray(2 * 7), 2, 7, keys)
    }

    @Test
    fun `parseKeys keeps space entry and strips CRLF`() {
        assertEquals(listOf("a", " ", "b"), CtcDecoder.parseKeys("a\r\n \r\nb\r\n"))
        assertEquals(listOf("a", "b"), CtcDecoder.parseKeys("a\nb"))
        assertEquals(emptyList<String>(), CtcDecoder.parseKeys(""))
    }

    @Test
    fun `validateKeys reports empty lines and size mismatch`() {
        assertNull(CtcDecoder.validateKeys(keys, numClasses = 4))
        assertNull(CtcDecoder.validateKeys(keys, numClasses = 5))
        assertNotNull(CtcDecoder.validateKeys(keys, numClasses = 6))
        assertNotNull(CtcDecoder.validateKeys(listOf("a", "", "b")))
        assertNotNull(CtcDecoder.validateKeys(emptyList()))
    }
}
