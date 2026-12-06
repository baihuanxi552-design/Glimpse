package io.glimpse.extractor.douyin.sign

/**
 * 纯 Kotlin 国密 SM3 哈希实现（GM/T 0004-2012）。
 * 使用 IntArray 存储 32 位位模式并在运算期全部转换为 UInt，避免任何有符号扩位问题，且无需 ExperimentalUnsignedTypes。
 */
internal object Sm3 {
    private val IV = intArrayOf(
        0x7380166F, 0x4914B2B9, 0x172442D7, 0xDA8A0600.toInt(),
        0xA96F30BC.toInt(), 0x163138AA, 0xE38DEE4D.toInt(), 0xB0FB0E4E.toInt()
    )

    private val TJ = IntArray(64) { j ->
        if (j < 16) 0x79CC4519 else 0x7A879D8A
    }

    fun digest(data: ByteArray): ByteArray {
        val bitLen = data.size.toLong() * 8L
        val zeroPadLen = ((56 - (data.size + 1) % 64) + 64) % 64
        val padded = ByteArray(data.size + 1 + zeroPadLen + 8)
        data.copyInto(padded)
        padded[data.size] = 0x80.toByte()
        for (i in 0 until 8) {
            padded[padded.size - 1 - i] = ((bitLen ushr (i * 8)) and 0xFFL).toByte()
        }

        val v = UIntArrayCompat(IV)
        val w = IntArray(68)
        val w1 = IntArray(64)

        var offset = 0
        while (offset < padded.size) {
            for (i in 0 until 16) {
                val base = offset + i * 4
                w[i] = ((padded[base].toInt() and 0xFF) shl 24) or
                    ((padded[base + 1].toInt() and 0xFF) shl 16) or
                    ((padded[base + 2].toInt() and 0xFF) shl 8) or
                    (padded[base + 3].toInt() and 0xFF)
            }
            for (j in 16 until 68) {
                val x = w[j - 16].toUInt() xor w[j - 9].toUInt() xor rotl(w[j - 3].toUInt(), 15)
                w[j] = (p1(x) xor rotl(w[j - 13].toUInt(), 7) xor w[j - 6].toUInt()).toInt()
            }
            for (j in 0 until 64) {
                w1[j] = w[j] xor w[j + 4]
            }

            var a = v[0]
            var b = v[1]
            var c = v[2]
            var d = v[3]
            var e = v[4]
            var f = v[5]
            var g = v[6]
            var h = v[7]

            for (j in 0 until 64) {
                val a12 = rotl(a, 12)
                val ss1 = rotl(a12 + e + rotl(TJ[j].toUInt(), j % 32), 7)
                val ss2 = ss1 xor a12
                val tt1 = ff(j, a, b, c) + d + ss2 + w1[j].toUInt()
                val tt2 = gg(j, e, f, g) + h + ss1 + w[j].toUInt()
                d = c
                c = rotl(b, 9)
                b = a
                a = tt1
                h = g
                g = rotl(f, 19)
                f = e
                e = p0(tt2)
            }

            v[0] = v[0] xor a
            v[1] = v[1] xor b
            v[2] = v[2] xor c
            v[3] = v[3] xor d
            v[4] = v[4] xor e
            v[5] = v[5] xor f
            v[6] = v[6] xor g
            v[7] = v[7] xor h

            offset += 64
        }

        val out = ByteArray(32)
        for (i in 0 until 8) {
            val word = v[i]
            out[i * 4] = ((word shr 24) and 0xFFu).toByte()
            out[i * 4 + 1] = ((word shr 16) and 0xFFu).toByte()
            out[i * 4 + 2] = ((word shr 8) and 0xFFu).toByte()
            out[i * 4 + 3] = (word and 0xFFu).toByte()
        }
        return out
    }

    fun digestHex(data: ByteArray): String =
        digest(data).joinToString(separator = "") { byte ->
            (byte.toInt() and 0xFF).toString(16).padStart(2, '0')
        }

    private class UIntArrayCompat(initial: IntArray) {
        private val raw = initial.copyOf()
        operator fun get(index: Int): UInt = raw[index].toUInt()
        operator fun set(index: Int, value: UInt) {
            raw[index] = value.toInt()
        }
    }

    private fun rotl(x: UInt, n: Int): UInt {
        val k = n and 31
        if (k == 0) return x
        return (x shl k) or (x shr (32 - k))
    }

    private fun ff(j: Int, x: UInt, y: UInt, z: UInt): UInt =
        if (j < 16) x xor y xor z else (x and y) or (x and z) or (y and z)

    private fun gg(j: Int, x: UInt, y: UInt, z: UInt): UInt =
        if (j < 16) x xor y xor z else (x and y) or (x.inv() and z)

    private fun p0(x: UInt): UInt = x xor rotl(x, 9) xor rotl(x, 17)

    private fun p1(x: UInt): UInt = x xor rotl(x, 15) xor rotl(x, 23)
}
