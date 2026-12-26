package org.autojs.feature.yolo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YoloTypesTest {

    private fun config() = YoloConfig(
        labels = listOf("aixin", "pinglun", "2", "4"),
    )

    /** channels=8, anchors=2; anchor0 aixin 0.9 at (320,320,40,40). */
    private fun raw(): FloatArray {
        val anchors = 2
        val raw = FloatArray(8 * anchors)
        raw[0] = 320f; raw[1] = 100f          // cx
        raw[anchors] = 320f; raw[anchors + 1] = 100f // cy
        raw[2 * anchors] = 40f; raw[2 * anchors + 1] = 20f // w
        raw[3 * anchors] = 40f; raw[3 * anchors + 1] = 20f // h
        raw[4 * anchors] = 0.9f               // aixin anchor0
        raw[5 * anchors + 1] = 0.8f           // pinglun anchor1
        return raw
    }

    @Test
    fun `defaults keep letterbox rgb preprocessing`() {
        val config = config()
        assertEquals(YoloConfig.PreprocessMode.LETTERBOX, config.preprocessMode)
        assertEquals(YoloConfig.ChannelOrder.RGB, config.channelOrder)
        // FP16 arithmetic and debug diagnostics are opt-in.
        assertFalse(config.useFp16Arithmetic)
        assertFalse(config.debug)
    }

    @Test
    fun `letterbox decode maps back through pad and scale`() {
        // 1080x2400 screenshot, scale 640/2400, padX 176.
        val dets = YoloDecoder.decode(
            raw(), 8, 2, config(),
            scale = 640f / 2400f, padX = 176f, padY = 0f,
            imageWidth = 1080, imageHeight = 2400,
        )
        assertEquals(2, dets.size)
        val aixin = dets.first { it.name == "aixin" }
        assertEquals(0.9f, aixin.confidence, 1e-6f)
        // cx 320 -> (320-176)/scale = 540 centre of the 1080-wide image.
        assertEquals(540f, aixin.centerX, 1f)
        assertEquals(1200f, aixin.centerY, 1f)
    }

    @Test
    fun `stretch decode uses per-axis scales and no pad`() {
        val dets = YoloDecoder.decode(
            raw(), 8, 2, config(),
            scaleX = 640f / 1080f, scaleY = 640f / 2400f,
            padX = 0f, padY = 0f,
            imageWidth = 1080, imageHeight = 2400,
        )
        val aixin = dets.first { it.name == "aixin" }
        assertEquals(540f, aixin.centerX, 1f)
        assertEquals(1200f, aixin.centerY, 1f)
        // Box width 40 input px -> 40/scaleX original px, height 40/scaleY.
        assertEquals(40f / (640f / 1080f), aixin.right - aixin.left, 1f)
        assertEquals(40f / (640f / 2400f), aixin.bottom - aixin.top, 1f)
    }

    @Test
    fun `sigmoid applies only when scores look like logits`() {
        val probabilities = raw()
        assertFalse(YoloScores.applySigmoidIfLogits(probabilities, 8, 2))
        assertEquals(0.9f, probabilities[4 * 2], 1e-6f)

        val logits = raw()
        logits[4 * 2] = 2.2f      // sigmoid ~= 0.9
        logits[5 * 2 + 1] = -9f   // background logit
        assertTrue(YoloScores.looksLikeLogits(logits, 8, 2))
        assertTrue(YoloScores.applySigmoidIfLogits(logits, 8, 2))
        assertEquals(0.9f, logits[4 * 2], 0.01f)
        assertTrue(logits[5 * 2 + 1] < 0.001f)
        // Box channels are never transformed.
        assertEquals(320f, logits[0], 1e-6f)
    }

    @Test
    fun `raw stats report shape channels and top scores`() {
        val stats = YoloRawStats.summarize(
            shape = intArrayOf(8400, 8, 1),
            raw = raw(),
            channels = 8,
            anchors = 2,
            labels = config().labels,
            input = FloatArray(3 * 4 * 4) { 0.5f },
            inputSize = 4,
            preprocess = "letterbox/rgb",
            sigmoidApplied = false,
        )
        assertTrue(stats.contains("shape=[8400, 8, 1]"))
        assertTrue(stats.contains("preprocess=letterbox/rgb"))
        assertTrue(stats.contains("ch0(cx)"))
        assertTrue(stats.contains("ch4(aixin)"))
        assertTrue(stats.contains("aixin score=0.9000"))
        assertTrue(stats.contains("input plane0"))
    }
}
