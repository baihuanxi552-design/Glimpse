package io.glimpse.core.media

import java.io.ByteArrayOutputStream

/**
 * 从动态照片 XMP 中解析出的视频偏移与容器信息。
 */
data class MotionPhotoXmpInfo(
    val motionPhotoFlag: Int?,
    val microVideoFlag: Int?,
    val containerItemLength: Long?,
    val microVideoOffset: Long?,
    val presentationTimestampUs: Long?
)

/**
 * 纯 Kotlin 字节级 Google Motion Photo V1 + Legacy MicroVideo 双标准无损封装器。
 *
 * 安全性保障：
 * 1. 严格校验 JPEG SOI（FF D8）与 MP4 ftyp（offset 4..7 == "ftyp"）魔数；
 * 2. 严格按 JPEG Marker 段长度（2 字节大端长度）状态机推进，绝不暴力扫描首个 FF D9，防止误伤 EXIF 缩略图；
 * 3. 自动剔除可能冲突的旧版 MotionPhoto/MicroVideo XMP，完整保留原有 APP0 与 Exif 段；
 * 4. 写入 APP1 标准 XMP 后在主图真实 EOI（FF D9）末尾无损追加原始 MP4。
 */
object MotionPhotoMuxer {
    private const val XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000"
    private val XMP_HEADER_BYTES = XMP_HEADER.encodeToByteArray()

    fun isStandardJpeg(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()

    fun isStandardMp4(bytes: ByteArray): Boolean =
        bytes.size >= 12 &&
            bytes[4] == 'f'.code.toByte() &&
            bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() &&
            bytes[7] == 'p'.code.toByte()

    /**
     * 将标准 JPEG 与标准 MP4 无损合成为兼容 Google Photos / 小米 HyperOS 相册的动态照片。
     */
    fun buildMotionPhoto(
        jpegBytes: ByteArray,
        mp4Bytes: ByteArray,
        presentationTimestampUs: Long = 0L
    ): ByteArray {
        require(isStandardJpeg(jpegBytes)) {
            "输入图片必须是标准 JPEG（需以 FF D8 FF 开头）"
        }
        require(isStandardMp4(mp4Bytes)) {
            "实况配套视频必须是标准 MP4/ISOBMFF（偏移 4..7 需包含 ftyp 魔数）"
        }

        val xmpPacket = buildDualStandardXmpXml(
            mp4SizeBytes = mp4Bytes.size.toLong(),
            presentationTimestampUs = presentationTimestampUs
        ).encodeToByteArray()
        val app1Segment = buildApp1XmpSegment(xmpPacket)

        val segmentsBeforeInsert = ArrayList<ByteArray>()
        val segmentsAfterInsert = ArrayList<ByteArray>()
        var seenNonAppSegment = false

        var pos = 2 // 跳过 SOI (FF D8)
        var foundEoi = false

        while (pos < jpegBytes.size) {
            if (jpegBytes[pos] != 0xFF.toByte()) {
                error("JPEG 结构损坏：偏移 $pos 处缺少 Marker 前缀 0xFF")
            }
            while (pos < jpegBytes.size && jpegBytes[pos] == 0xFF.toByte()) {
                pos++
            }
            if (pos >= jpegBytes.size) {
                error("JPEG 结构截断：Marker 未完整结束")
            }

            val marker = jpegBytes[pos].toInt() and 0xFF
            pos++

            if (marker == 0xD9) {
                // EOI 结束
                foundEoi = true
                break
            }

            // 无长度负载的独立标记（RST0..7 / TEM / 0x00）
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7) {
                val standalone = byteArrayOf(0xFF.toByte(), marker.toByte())
                if (!seenNonAppSegment) segmentsBeforeInsert.add(standalone)
                else segmentsAfterInsert.add(standalone)
                continue
            }

            require(pos + 2 <= jpegBytes.size) {
                "JPEG Marker 0x${marker.toString(16)} 缺少 2 字节长度字段"
            }
            val segLen = ((jpegBytes[pos].toInt() and 0xFF) shl 8) or
                (jpegBytes[pos + 1].toInt() and 0xFF)
            require(segLen >= 2 && pos + segLen <= jpegBytes.size) {
                "JPEG Marker 0x${marker.toString(16)} 长度越界：$segLen"
            }

            if (marker == 0xDA) {
                // SOS (Start of Scan)：先跳过 SOS 头，再在熵编码流中安全扫描至真实 EOI (FF D9)
                seenNonAppSegment = true
                val sosStart = pos - 2
                val entropyStart = pos + segLen
                val eoiMarkerStart = findRealEoiAfterSos(jpegBytes, entropyStart)
                // 包含 SOS 头 + 熵编码流 + 真实 EOI (FF D9)
                val tailChunk = jpegBytes.copyOfRange(sosStart, eoiMarkerStart + 2)
                segmentsAfterInsert.add(tailChunk)
                foundEoi = true
                break
            }

            val segStart = pos - 2
            val segEnd = pos + segLen
            val isConflictingXmp = marker == 0xE1 && isConflictingMotionXmp(jpegBytes, pos + 2, segEnd)

            if (!isConflictingXmp) {
                val slice = jpegBytes.copyOfRange(segStart, segEnd)
                if (!seenNonAppSegment && marker in 0xE0..0xEF) {
                    segmentsBeforeInsert.add(slice)
                } else {
                    seenNonAppSegment = true
                    segmentsAfterInsert.add(slice)
                }
            }
            pos = segEnd
        }

        require(foundEoi) { "JPEG 缺少合法的主图像结束标记 EOI (FF D9)" }

        val totalSize = 2 +
            segmentsBeforeInsert.sumOf { it.size } +
            app1Segment.size +
            segmentsAfterInsert.sumOf { it.size } +
            mp4Bytes.size

        val out = ByteArrayOutputStream(totalSize)
        out.write(0xFF)
        out.write(0xD8)
        for (seg in segmentsBeforeInsert) out.write(seg)
        out.write(app1Segment)
        for (seg in segmentsAfterInsert) out.write(seg)
        out.write(mp4Bytes)
        return out.toByteArray()
    }

    /**
     * 解析动态照片文件内嵌入的 XMP 元数据，用于校验与反向拆解。
     */
    fun parseXmpOffsets(motionPhotoBytes: ByteArray): MotionPhotoXmpInfo? {
        if (!isStandardJpeg(motionPhotoBytes)) return null
        var pos = 2
        while (pos < motionPhotoBytes.size) {
            if (motionPhotoBytes[pos] != 0xFF.toByte()) return null
            while (pos < motionPhotoBytes.size && motionPhotoBytes[pos] == 0xFF.toByte()) pos++
            if (pos >= motionPhotoBytes.size) return null
            val marker = motionPhotoBytes[pos].toInt() and 0xFF
            pos++
            if (marker == 0xD9 || marker == 0xDA) break
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7) continue
            if (pos + 2 > motionPhotoBytes.size) return null
            val segLen = ((motionPhotoBytes[pos].toInt() and 0xFF) shl 8) or
                (motionPhotoBytes[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > motionPhotoBytes.size) return null
            val segEnd = pos + segLen
            if (marker == 0xE1 && startsWithXmpHeader(motionPhotoBytes, pos + 2, segEnd)) {
                val xmlStart = pos + 2 + XMP_HEADER_BYTES.size
                val xml = motionPhotoBytes.decodeToString(xmlStart, segEnd)
                if (xml.contains("MotionPhoto") || xml.contains("MicroVideo")) {
                    return MotionPhotoXmpInfo(
                        motionPhotoFlag = extractXmlAttr(xml, "MotionPhoto")?.toIntOrNull(),
                        microVideoFlag = extractXmlAttr(xml, "MicroVideo")?.toIntOrNull(),
                        containerItemLength = extractMotionPhotoItemLength(xml),
                        microVideoOffset = extractXmlAttr(xml, "MicroVideoOffset")?.toLongOrNull(),
                        presentationTimestampUs = extractXmlAttr(xml, "MotionPhotoPresentationTimestampUs")?.toLongOrNull()
                            ?: extractXmlAttr(xml, "MicroVideoPresentationTimestampUs")?.toLongOrNull()
                    )
                }
            }
            pos = segEnd
        }
        return null
    }

    /**
     * 按标准 XMP 声明的偏移无损提取出尾部内嵌的原始 MP4 字节流。
     */
    fun extractEmbeddedMp4(motionPhotoBytes: ByteArray): ByteArray {
        val info = parseXmpOffsets(motionPhotoBytes)
            ?: error("文件中未找到有效的 Motion Photo XMP 元数据")
        val mp4LenLong = info.containerItemLength ?: info.microVideoOffset
            ?: error("XMP 元数据中缺少视频长度偏移")
        val mp4Len = mp4LenLong.toInt()
        require(mp4Len > 12 && mp4Len < motionPhotoBytes.size) {
            "XMP 视频偏移非法：$mp4Len"
        }
        val startOffset = motionPhotoBytes.size - mp4Len
        val mp4 = motionPhotoBytes.copyOfRange(startOffset, motionPhotoBytes.size)
        require(isStandardMp4(mp4)) { "按 XMP 偏移切片后未检测到标准 MP4 ftyp 魔数" }
        return mp4
    }

    private fun findRealEoiAfterSos(bytes: ByteArray, start: Int): Int {
        var i = start
        while (i + 1 < bytes.size) {
            if (bytes[i] == 0xFF.toByte()) {
                val next = bytes[i + 1].toInt() and 0xFF
                when {
                    next == 0x00 -> i += 2 // 熵编码字节填充 FF 00，跳过
                    next == 0xFF -> i += 1 // 连续填充 0xFF
                    next in 0xD0..0xD7 -> i += 2 // RST 重启标记
                    next == 0xD9 -> return i // 真正的图像 EOI
                    else -> i += 2
                }
            } else {
                i++
            }
        }
        error("SOS 熵编码区结束后未找到合法 EOI (FF D9)")
    }

    private fun isConflictingMotionXmp(bytes: ByteArray, payloadStart: Int, segEnd: Int): Boolean {
        if (!startsWithXmpHeader(bytes, payloadStart, segEnd)) return false
        val xml = bytes.decodeToString(payloadStart + XMP_HEADER_BYTES.size, segEnd)
        return xml.contains("MotionPhoto", ignoreCase = true) ||
            xml.contains("MicroVideo", ignoreCase = true) ||
            xml.contains("Container:Directory", ignoreCase = true)
    }

    private fun startsWithXmpHeader(bytes: ByteArray, payloadStart: Int, segEnd: Int): Boolean {
        if (payloadStart + XMP_HEADER_BYTES.size > segEnd) return false
        for (i in XMP_HEADER_BYTES.indices) {
            if (bytes[payloadStart + i] != XMP_HEADER_BYTES[i]) return false
        }
        return true
    }

    private fun buildApp1XmpSegment(xmpXmlBytes: ByteArray): ByteArray {
        val payloadSize = XMP_HEADER_BYTES.size + xmpXmlBytes.size
        val segLen = 2 + payloadSize
        require(segLen <= 0xFFFF) { "XMP APP1 段超出 JPEG 最大段长限制：$segLen" }
        val out = ByteArray(2 + segLen)
        out[0] = 0xFF.toByte()
        out[1] = 0xE1.toByte()
        out[2] = ((segLen ushr 8) and 0xFF).toByte()
        out[3] = (segLen and 0xFF).toByte()
        XMP_HEADER_BYTES.copyInto(out, destinationOffset = 4)
        xmpXmlBytes.copyInto(out, destinationOffset = 4 + XMP_HEADER_BYTES.size)
        return out
    }

    private fun buildDualStandardXmpXml(
        mp4SizeBytes: Long,
        presentationTimestampUs: Long
    ): String = """
        <x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Adobe XMP Core 5.1.0-jc003">
          <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
            <rdf:Description rdf:about=""
              xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
              xmlns:Container="http://ns.google.com/photos/1.0/container/"
              xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
              GCamera:MotionPhoto="1"
              GCamera:MotionPhotoVersion="1"
              GCamera:MotionPhotoPresentationTimestampUs="$presentationTimestampUs"
              GCamera:MicroVideo="1"
              GCamera:MicroVideoVersion="1"
              GCamera:MicroVideoOffset="$mp4SizeBytes"
              GCamera:MicroVideoPresentationTimestampUs="$presentationTimestampUs">
              <Container:Directory>
                <rdf:Seq>
                  <rdf:li rdf:parseType="Resource">
                    <Container:Item
                      Item:Mime="image/jpeg"
                      Item:Semantic="Primary"
                      Item:Length="0"
                      Item:Padding="0"/>
                  </rdf:li>
                  <rdf:li rdf:parseType="Resource">
                    <Container:Item
                      Item:Mime="video/mp4"
                      Item:Semantic="MotionPhoto"
                      Item:Length="$mp4SizeBytes"
                      Item:Padding="0"/>
                  </rdf:li>
                </rdf:Seq>
              </Container:Directory>
            </rdf:Description>
          </rdf:RDF>
        </x:xmpmeta>
    """.trimIndent()

    private fun extractXmlAttr(xml: String, attrSuffix: String): String? =
        Regex("""(?:GCamera|Camera):$attrSuffix="(\d+)"""").find(xml)?.groupValues?.getOrNull(1)

    private fun extractMotionPhotoItemLength(xml: String): Long? {
        val itemMatch = Regex(
            """<Container:Item[^>]*Item:Semantic="MotionPhoto"[^>]*Item:Length="(\d+)"[^>]*/?>""",
            setOf(RegexOption.DOT_MATCHES_ALL)
        ).find(xml) ?: Regex(
            """<Container:Item[^>]*Item:Length="(\d+)"[^>]*Item:Semantic="MotionPhoto"[^>]*/?>""",
            setOf(RegexOption.DOT_MATCHES_ALL)
        ).find(xml)
        return itemMatch?.groupValues?.getOrNull(1)?.toLongOrNull()
    }
}
