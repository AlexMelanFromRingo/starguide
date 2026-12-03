package starguide.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import starguide.app.camera.CaptureSessionInfo
import starguide.app.camera.CaptureSettings
import starguide.app.camera.CapturedFrame
import starguide.app.process.FrameDecoders
import starguide.app.process.FrameSource
import starguide.app.process.Rejection
import starguide.app.process.StackWorker
import starguide.app.process.pixelBudget
import starguide.app.process.sessionSources
import starguide.core.image.CfaPattern
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlin.io.path.createTempDirectory

class FrameDecodersTest {
    @Test
    fun smallImagesAreNotScaled() {
        assertEquals(4000 to 3000, FrameDecoders.targetSize(4000, 3000, 24_000_000))
        assertEquals(1 to 1, FrameDecoders.targetSize(1, 1, 1))
    }

    @Test
    fun largeImagesFitThePixelBudgetKeepingAspect() {
        for ((w, h, max) in listOf(Triple(8160, 6120, 24_000_000L), Triple(12000, 9000, 12_000_000L), Triple(6000, 4000, 1_000_000L), Triple(9000, 16000, 2_000_000L))) {
            val (tw, th) = FrameDecoders.targetSize(w, h, max)
            assertTrue("$tw×$th > $max", tw.toLong() * th <= max)
            // не слишком мелко: ≥ 99 % бюджета, пропорции сохранены с точностью до пикселя
            assertTrue("$tw×$th слишком мало для $max", tw.toLong() * th >= max * 0.99)
            assertEquals(w.toDouble() / h, tw.toDouble() / th, 2.0 / minOf(tw, th))
        }
    }

    @Test
    fun extremeAspectNeverGoesBelowOnePixel() {
        val (tw, th) = FrameDecoders.targetSize(100_000, 2, 1000)
        assertTrue(tw >= 1 && th >= 1 && tw.toLong() * th <= 1000)
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroSizeIsRejected() {
        FrameDecoders.targetSize(0, 100, 1000)
    }

    @Test
    fun longSideLimit() {
        assertEquals(2000 to 1500, FrameDecoders.targetSizeLongSide(4000, 3000, 2000))
        assertEquals(1500 to 2000, FrameDecoders.targetSizeLongSide(3000, 4000, 2000))
        assertEquals(800 to 600, FrameDecoders.targetSizeLongSide(800, 600, 2000))
    }

    @Test
    fun exifTimeWithAndWithoutOffset() {
        val kyiv = ZoneId.of("Europe/Kyiv")
        assertEquals(Instant.parse("2026-12-03T20:15:07Z"), FrameDecoders.exifInstant("2026:12:03 22:15:07", "+02:00", kyiv))
        // без смещения — время места
        assertEquals(Instant.parse("2026-12-03T20:15:07Z"), FrameDecoders.exifInstant("2026:12:03 22:15:07", null, kyiv))
        assertEquals(Instant.parse("2026-07-01T00:00:00Z"), FrameDecoders.exifInstant("2026:07:01 03:00:00", "", kyiv))
        assertNull(FrameDecoders.exifInstant("    :  :     :  :  ", null, kyiv))
        assertNull(FrameDecoders.exifInstant(null, "+02:00", kyiv))
        assertNull(FrameDecoders.exifInstant("garbage", null, kyiv))
    }

    @Test
    fun fovFromEquivalentFocalLength() {
        assertEquals(73.74, FrameDecoders.fovForEquiv35(24.0), 0.01)
        assertEquals(39.6, FrameDecoders.fovForEquiv35(50.0), 0.05)
    }

    @Test
    fun cfaCodes() {
        assertEquals(CfaPattern.RGGB, FrameDecoders.cfaPattern(0))
        assertEquals(CfaPattern.BGGR, FrameDecoders.cfaPattern(3))
        assertNull(FrameDecoders.cfaPattern(4)) // RGB — не Байер
    }

    @Test
    fun pixelBudgetFollowsHeap() {
        assertEquals(24_000_000, pixelBudget(2L shl 30))
        val mid = pixelBudget(512L shl 20)
        assertTrue("$mid", mid in 12_000_000..17_000_000)
        assertEquals(2_000_000, pixelBudget(64L shl 20))
    }

    @Test
    fun sessionUsesRawOnlyWhenEveryLightHasIt() {
        val dir = createTempDirectory("session").toFile()
        File(dir, "a.raw16").writeBytes(ByteArray(8))
        File(dir, "b.raw16").writeBytes(ByteArray(8))
        File(dir, "d.raw16").writeBytes(ByteArray(8))
        val settings = CaptureSettings("0", exposureS = 10.0, iso = 1600, frames = 2)
        fun frame(i: Int, dark: Boolean, raw: String?, jpeg: String?) = CapturedFrame(i, dark, 0, 8_000_000_000L, 1600, jpegUri = jpeg, rawFile = raw)
        val withRaw = CaptureSessionInfo(
            "s", 0, settings,
            frames = listOf(frame(0, false, "a.raw16", "content://j/0"), frame(1, false, "b.raw16", "content://j/1"), frame(2, true, "d.raw16", "content://j/2")),
        )
        val (l, d) = sessionSources(dir, withRaw)
        assertEquals(2, l.size)
        assertTrue(l.all { it is FrameSource.Raw })
        assertEquals(8.0, l[0].exposureS!!, 1e-9)
        assertEquals(1, d.size)
        // у одного кадра RAW нет — все берутся из JPEG
        val mixed = withRaw.copy(frames = listOf(frame(0, false, "a.raw16", "content://j/0"), frame(1, false, "missing.raw16", "content://j/1")))
        val (l2, _) = sessionSources(dir, mixed)
        assertEquals(listOf("content://j/0", "content://j/1"), l2.map { (it as FrameSource.Media).uri })
        dir.deleteRecursively()
    }

    @Test
    fun rejectedListSurvivesDataRoundTripAndIsCapped() {
        val many = (1..100).map { Rejection(it, "reason ".repeat(40)) }
        val encoded = StackWorker.encodeRejected(many)
        assertTrue("лимит Data 10 КБ: ${encoded.length}", encoded.toByteArray().size < 7000)
        val back = StackWorker.decodeRejected(encoded)
        assertTrue("${back.size}", back.size in 30..40)
        assertEquals(1, back.first().index)
        assertEquals(120, back.first().reason.length)
        // кириллица — 2 байта на символ: записей меньше, но в лимите
        val cyr = StackWorker.encodeRejected((1..100).map { Rejection(it, "кадр не совмещается ".repeat(10)) })
        assertTrue("${cyr.toByteArray().size}", cyr.toByteArray().size < 7000)
        assertTrue(StackWorker.decodeRejected(cyr).size >= 15)
        // короткие причины — все 40
        assertEquals(40, StackWorker.decodeRejected(StackWorker.encodeRejected((1..100).map { Rejection(it, "нет звёзд") })).size)
        assertEquals(emptyList<Rejection>(), StackWorker.decodeRejected("not json"))
    }
}
