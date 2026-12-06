package io.glimpse.extractor.douyin.sign

import io.glimpse.extractor.api.SignInput
import io.glimpse.extractor.api.SignatureProvider
import kotlin.random.Random

/**
 * 抖音 Web 端 `a_bogus` 纯 Kotlin 签名实现（参照 Apache-2.0 公开协议规范自主重写）。
 * 核心流水线：双重 SM3 参数/请求体摘要 + RC4 加密 UA 的 SM3 摘要 + 时间戳/环境组包 + 魔改 RC4 + s4 自定义 Base64。
 */
class ABogusSigner(
    private val browserFingerprint: String = DEFAULT_WIN32_FINGERPRINT
) : SignatureProvider {
    override val name: String = "douyin-a-bogus-pure-kotlin"

    override fun sign(params: SignInput): String {
        val startMs = params.timestampMs
        val endMs = params.timestampMs

        val array1 = doubleSm3WithSalt(params.queryString.encodeToByteArray())
        val array2 = doubleSm3WithSalt(params.body.encodeToByteArray())
        val uaEncrypted = rc4Encrypt(UA_KEY, params.userAgent.encodeToByteArray())
        val uaB64 = standardBase64Encode(uaEncrypted, ALPHABET_UA)
        val array3 = Sm3.digest(uaB64.encodeToByteArray()).map { it.toInt() and 0xFF }

        val abDir = HashMap<Int, Int>(48)
        abDir[8] = 3
        abDir[18] = 44
        abDir[66] = 0
        abDir[69] = 0
        abDir[70] = 0
        abDir[71] = 0

        // 开始时间戳（毫秒）
        abDir[20] = ((startMs ushr 24) and 0xFFL).toInt()
        abDir[21] = ((startMs ushr 16) and 0xFFL).toInt()
        abDir[22] = ((startMs ushr 8) and 0xFFL).toInt()
        abDir[23] = (startMs and 0xFFL).toInt()
        abDir[24] = (startMs ushr 32).toInt()
        abDir[25] = (startMs ushr 40).toInt()

        // 请求选项 [0, 1, 14]
        val opt0 = 0
        val opt1 = 1
        val opt2 = 14
        abDir[26] = (opt0 ushr 24) and 0xFF
        abDir[27] = (opt0 ushr 16) and 0xFF
        abDir[28] = (opt0 ushr 8) and 0xFF
        abDir[29] = opt0 and 0xFF

        abDir[30] = (opt1 / 256) and 0xFF
        abDir[31] = (opt1 % 256) and 0xFF
        abDir[32] = (opt1 ushr 24) and 0xFF
        abDir[33] = (opt1 ushr 16) and 0xFF

        abDir[34] = (opt2 ushr 24) and 0xFF
        abDir[35] = (opt2 ushr 16) and 0xFF
        abDir[36] = (opt2 ushr 8) and 0xFF
        abDir[37] = opt2 and 0xFF

        // 请求参数与 UA 摘要采样字节
        abDir[38] = array1[21]
        abDir[39] = array1[22]
        abDir[40] = array2[21]
        abDir[41] = array2[22]
        abDir[42] = array3[23]
        abDir[43] = array3[24]

        // 结束时间戳（毫秒）
        abDir[44] = ((endMs ushr 24) and 0xFFL).toInt()
        abDir[45] = ((endMs ushr 16) and 0xFFL).toInt()
        abDir[46] = ((endMs ushr 8) and 0xFFL).toInt()
        abDir[47] = (endMs and 0xFFL).toInt()
        abDir[48] = abDir.getValue(8)
        abDir[49] = (endMs ushr 32).toInt()
        abDir[50] = (endMs ushr 40).toInt()

        // pageId = 0, aid = 6383
        abDir[51] = 0
        abDir[52] = 0
        abDir[53] = 0
        abDir[54] = 0
        abDir[55] = 0
        abDir[56] = AID
        abDir[57] = AID and 0xFF
        abDir[58] = (AID ushr 8) and 0xFF
        abDir[59] = (AID ushr 16) and 0xFF
        abDir[60] = (AID ushr 24) and 0xFF

        val fpLen = browserFingerprint.length
        abDir[64] = fpLen
        abDir[65] = fpLen

        val payload = ArrayList<Int>(44 + fpLen + 1)
        for (idx in SORT_INDEX) {
            payload.add(abDir[idx] ?: 0)
        }
        for (ch in browserFingerprint) {
            payload.add(ch.code)
        }

        var abXor = 0
        for (i in 0 until SORT_INDEX_2.size - 1) {
            if (i == 0) {
                abXor = abDir[SORT_INDEX_2[0]] ?: 0
            }
            abXor = abXor xor (abDir[SORT_INDEX_2[i + 1]] ?: 0)
        }
        payload.add(abXor)

        val randomPrefix = generateRandomPrefix(params.randomSeed)
        val transformed = transformBytes(payload)
        val combined = IntArray(randomPrefix.size + transformed.size)
        randomPrefix.copyInto(combined, 0)
        transformed.copyInto(combined, randomPrefix.size)

        return abogusEncode(combined, ALPHABET_MAIN)
    }

    private fun doubleSm3WithSalt(rawBytes: ByteArray): List<Int> {
        val firstInput = rawBytes + SALT_BYTES
        val firstHash = Sm3.digest(firstInput)
        val secondHash = Sm3.digest(firstHash)
        return secondHash.map { it.toInt() and 0xFF }
    }

    private fun generateRandomPrefix(randomSeed: ByteArray?): IntArray {
        val out = IntArray(12)
        for (group in 0 until 3) {
            val rd = if (randomSeed != null && randomSeed.size >= (group + 1) * 2) {
                ((randomSeed[group * 2].toInt() and 0xFF) shl 8) or
                    (randomSeed[group * 2 + 1].toInt() and 0xFF)
            } else {
                Random.nextInt(0, 10_000)
            }
            val base = group * 4
            out[base] = ((rd and 255) and 170) or 1
            out[base + 1] = ((rd and 255) and 85) or 2
            out[base + 2] = ((rd ushr 8) and 170) or 5
            out[base + 3] = ((rd ushr 8) and 85) or 40
        }
        return out
    }

    private fun transformBytes(input: List<Int>): IntArray {
        val sbox = INITIAL_SBOX.copyOf()
        val result = IntArray(input.size)
        var indexB = sbox[1]
        var initialValue = 0
        var valueE = 0

        for (index in input.indices) {
            val sumInitial = if (index == 0) {
                initialValue = sbox[indexB]
                val s = indexB + initialValue
                sbox[1] = initialValue
                sbox[indexB] = indexB
                s
            } else {
                initialValue + valueE
            }

            val charValue = input[index]
            val modSum = sumInitial % sbox.size
            val valueF = sbox[modSum]
            result[index] = charValue xor valueF

            val nextPos = (index + 2) % sbox.size
            valueE = sbox[nextPos]
            val swapIdx = (indexB + valueE) % sbox.size
            initialValue = sbox[swapIdx]
            sbox[swapIdx] = sbox[nextPos]
            sbox[nextPos] = initialValue
            indexB = swapIdx
        }
        return result
    }

    private fun rc4Encrypt(key: ByteArray, plaintext: ByteArray): IntArray {
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0 until 256) {
            j = (j + s[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
            val tmp = s[i]
            s[i] = s[j]
            s[j] = tmp
        }
        var i = 0
        j = 0
        val out = IntArray(plaintext.size)
        for (idx in plaintext.indices) {
            i = (i + 1) and 0xFF
            j = (j + s[i]) and 0xFF
            val tmp = s[i]
            s[i] = s[j]
            s[j] = tmp
            val k = s[(s[i] + s[j]) and 0xFF]
            out[idx] = (plaintext[idx].toInt() and 0xFF) xor k
        }
        return out
    }

    private fun standardBase64Encode(bytes: IntArray, alphabet: String): String {
        val sb = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i] and 0xFF
            val hasB1 = i + 1 < bytes.size
            val hasB2 = i + 2 < bytes.size
            val b1 = if (hasB1) bytes[i + 1] and 0xFF else 0
            val b2 = if (hasB2) bytes[i + 2] and 0xFF else 0
            val n = (b0 shl 16) or (b1 shl 8) or b2

            sb.append(alphabet[(n ushr 18) and 0x3F])
            sb.append(alphabet[(n ushr 12) and 0x3F])
            sb.append(if (hasB1) alphabet[(n ushr 6) and 0x3F] else '=')
            sb.append(if (hasB2) alphabet[n and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }

    private fun abogusEncode(bytes: IntArray, alphabet: String): String {
        val sb = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i < bytes.size) {
            val n = when {
                i + 2 < bytes.size -> (bytes[i] shl 16) or (bytes[i + 1] shl 8) or bytes[i + 2]
                i + 1 < bytes.size -> (bytes[i] shl 16) or (bytes[i + 1] shl 8)
                else -> bytes[i] shl 16
            }
            sb.append(alphabet[(n and 0xFC0000) ushr 18])
            sb.append(alphabet[(n and 0x03F000) ushr 12])
            if (i + 1 < bytes.size) {
                sb.append(alphabet[(n and 0x0FC0) ushr 6])
            }
            if (i + 2 < bytes.size) {
                sb.append(alphabet[n and 0x3F])
            }
            i += 3
        }
        val rem = sb.length % 4
        if (rem != 0) {
            repeat(4 - rem) { sb.append('=') }
        }
        return sb.toString()
    }

    companion object {
        private const val AID = 6383
        private val SALT_BYTES = "cus".encodeToByteArray()
        private val UA_KEY = byteArrayOf(0x00, 0x01, 0x0E)

        private const val ALPHABET_MAIN =
            "Dkdpgh2ZmsQB80/MfvV36XI1R45-WUAlEixNLwoqYTOPuzKFjJnry79HbGcaStCe"
        private const val ALPHABET_UA =
            "ckdp1h4ZKsUB80/Mfvw36XIgR25+WQAlEi7NLboqYTOPuzmFjJnryx9HVGDaStCe"

        const val DEFAULT_WIN32_FINGERPRINT =
            "1920|1080|1948|1160|0|0|0|0|1920|1080|1920|1040|1920|1080|24|24|Win32"

        private val SORT_INDEX = intArrayOf(
            18, 20, 52, 26, 30, 34, 58, 38, 40, 53, 42, 21, 27, 54, 55, 31, 35, 57, 39, 41, 43, 22, 28,
            32, 60, 36, 23, 29, 33, 37, 44, 45, 59, 46, 47, 48, 49, 50, 24, 25, 65, 66, 70, 71
        )

        private val SORT_INDEX_2 = intArrayOf(
            18, 20, 26, 30, 34, 38, 40, 42, 21, 27, 31, 35, 39, 41, 43, 22, 28, 32, 36, 23, 29, 33, 37,
            44, 45, 46, 47, 48, 49, 50, 24, 25, 52, 53, 54, 55, 57, 58, 59, 60, 65, 66, 70, 71
        )

        private val INITIAL_SBOX = intArrayOf(
            121, 243, 55, 234, 103, 36, 47, 228, 30, 231, 106, 6, 115, 95, 78, 101, 250, 207, 198, 50,
            139, 227, 220, 105, 97, 143, 34, 28, 194, 215, 18, 100, 159, 160, 43, 8, 169, 217, 180, 120,
            247, 45, 90, 11, 27, 197, 46, 3, 84, 72, 5, 68, 62, 56, 221, 75, 144, 79, 73, 161,
            178, 81, 64, 187, 134, 117, 186, 118, 16, 241, 130, 71, 89, 147, 122, 129, 65, 40, 88, 150,
            110, 219, 199, 255, 181, 254, 48, 4, 195, 248, 208, 32, 116, 167, 69, 201, 17, 124, 125, 104,
            96, 83, 80, 127, 236, 108, 154, 126, 204, 15, 20, 135, 112, 158, 13, 1, 188, 164, 210, 237,
            222, 98, 212, 77, 253, 42, 170, 202, 26, 22, 29, 182, 251, 10, 173, 152, 58, 138, 54, 141,
            185, 33, 157, 31, 252, 132, 233, 235, 102, 196, 191, 223, 240, 148, 39, 123, 92, 82, 128, 109,
            57, 24, 38, 113, 209, 245, 2, 119, 153, 229, 189, 214, 230, 174, 232, 63, 52, 205, 86, 140,
            66, 175, 111, 171, 246, 133, 238, 193, 99, 60, 74, 91, 225, 51, 76, 37, 145, 211, 166, 151,
            213, 206, 0, 200, 244, 176, 218, 44, 184, 172, 49, 216, 93, 168, 53, 21, 183, 41, 67, 85,
            224, 155, 226, 242, 87, 177, 146, 70, 190, 12, 162, 19, 137, 114, 25, 165, 163, 192, 23, 59,
            9, 94, 179, 107, 35, 7, 142, 131, 239, 203, 149, 136, 61, 249, 14, 156
        )
    }
}
