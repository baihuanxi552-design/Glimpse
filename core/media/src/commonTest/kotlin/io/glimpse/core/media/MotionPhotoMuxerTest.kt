package io.glimpse.core.media

import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MotionPhotoMuxerTest {
    @Test
    fun `muxer preserves EXIF with internal FF D9 strips conflicting XMP and restores exact MP4`() {
        val jpegWithExifThumbnailAndOldXmp = buildSyntheticJpegWithExifThumbAndOldXmp()
        val originalMp4 = buildSyntheticMp4(payloadSize = 256)

        val motionPhoto = MotionPhotoMuxer.buildMotionPhoto(
            jpegBytes = jpegWithExifThumbnailAndOldXmp,
            mp4Bytes = originalMp4,
            presentationTimestampUs = 123456L
        )

        val xmpInfo = MotionPhotoMuxer.parseXmpOffsets(motionPhoto)
        assertNotNull(xmpInfo)
        assertEquals(1, xmpInfo.motionPhotoFlag)
        assertEquals(1, xmpInfo.microVideoFlag)
        assertEquals(originalMp4.size.toLong(), xmpInfo.containerItemLength)
        assertEquals(originalMp4.size.toLong(), xmpInfo.microVideoOffset)
        assertEquals(123456L, xmpInfo.presentationTimestampUs)

        // 确认旧冲突偏移 99999 已被剔除且保留了原 EXIF 标识
        val asciiView = motionPhoto.decodeToString(0, motionPhoto.size - originalMp4.size)
        assertFalse(asciiView.contains("99999"))
        assertTrue(asciiView.contains("Exif"))

        // 核心校验：按 XMP 偏移无损还原出的 MP4 与原始 MP4 逐字节完全一致
        val extractedMp4 = MotionPhotoMuxer.extractEmbeddedMp4(motionPhoto)
        assertContentEquals(originalMp4, extractedMp4)
    }

    @Test
    fun `muxer rejects non-JPEG image and non-ftyp mp4`() {
        val fakeWebp = "RIFF\u0000\u0000\u0000\u0000WEBP".encodeToByteArray()
        val validJpeg = buildSyntheticJpegWithExifThumbAndOldXmp()
        val validMp4 = buildSyntheticMp4(payloadSize = 64)
        val fakeMp4 = "NOT_AN_MP4_STREAM".encodeToByteArray()

        assertFailsWith<IllegalArgumentException> {
            MotionPhotoMuxer.buildMotionPhoto(fakeWebp, validMp4)
        }
        assertFailsWith<IllegalArgumentException> {
            MotionPhotoMuxer.buildMotionPhoto(validJpeg, fakeMp4)
        }
    }

    private fun buildSyntheticJpegWithExifThumbAndOldXmp(): ByteArray {
        val out = ByteArrayOutputStream()
        // SOI
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))

        // APP1: Exif 段，内部故意埋入缩略图 EOI 字节序列 FF D8 ... FF D9
        val exifPayload = "Exif\u0000\u0000".encodeToByteArray() +
            byteArrayOf(0x49, 0x49, 0x2A, 0x00, 0xFF.toByte(), 0xD8.toByte(), 0x11, 0x22, 0xFF.toByte(), 0xD9.toByte())
        writeSegment(out, 0xE1, exifPayload)

        // APP1: 旧版冲突 MotionPhoto XMP（应被剔除）
        val oldXmp = ("http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta><rdf:RDF>" +
            "<rdf:Description GCamera:MicroVideoOffset=\"99999\"/></rdf:RDF></x:xmpmeta>").encodeToByteArray()
        writeSegment(out, 0xE1, oldXmp)

        // SOF0
        writeSegment(out, 0xC0, byteArrayOf(0x08, 0x00, 0x10, 0x00, 0x10, 0x01, 0x01, 0x11, 0x00))

        // SOS + 熵编码数据（含 FF 00 字节填充）+ 主图像真实 EOI (FF D9)
        writeSegment(out, 0xDA, byteArrayOf(0x01, 0x01, 0x00, 0x00, 0x3F, 0x00))
        out.write(byteArrayOf(0x12, 0x34, 0xFF.toByte(), 0x00, 0x56, 0x78))
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    private fun writeSegment(out: ByteArrayOutputStream, markerLow: Int, payload: ByteArray) {
        val segLen = payload.size + 2
        out.write(0xFF)
        out.write(markerLow)
        out.write((segLen ushr 8) and 0xFF)
        out.write(segLen and 0xFF)
        out.write(payload)
    }

    private fun buildSyntheticMp4(payloadSize: Int): ByteArray {
        val out = ByteArray(16 + payloadSize)
        // ftyp box
        out[0] = 0x00; out[1] = 0x00; out[2] = 0x00; out[3] = 0x10
        out[4] = 'f'.code.toByte(); out[5] = 't'.code.toByte(); out[6] = 'y'.code.toByte(); out[7] = 'p'.code.toByte()
        out[8] = 'i'.code.toByte(); out[9] = 's'.code.toByte(); out[10] = 'o'.code.toByte(); out[11] = 'm'.code.toByte()
        for (i in 16 until out.size) {
            out[i] = ((i * 31) and 0xFF).toByte()
        }
        return out
    }
}
