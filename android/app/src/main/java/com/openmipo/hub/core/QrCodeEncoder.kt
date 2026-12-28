package com.openmipo.hub.core

import java.nio.charset.StandardCharsets

/**
 * Minimal, zero-dependency ISO/IEC 18004 QR Code encoder (Pure Kotlin, zero android.* imports).
 *
 * Supports Byte Mode with Error Correction Level M across Versions 1–6 (up to 106 UTF-8 bytes),
 * ideal for LAN Web Admin QR login URLs such as `http://192.168.1.192:8080/#qr=<20-char-token>`.
 */
data class QrMatrix(
    val size: Int,
    val version: Int,
    private val modules: BooleanArray,
) {
    fun isDark(row: Int, col: Int): Boolean = modules[row * size + col]

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QrMatrix) return false
        return size == other.size && version == other.version && modules.contentEquals(other.modules)
    }

    override fun hashCode(): Int = 31 * (31 * size + version) + modules.contentHashCode()
}

object QrCodeEncoder {

    private data class VersionSpec(
        val version: Int,
        val size: Int,
        val dataCodewords: Int,
        val numBlocks: Int,
        val ecPerBlock: Int,
        val alignCenter: Int, // -1 if none (V1)
    )

    // ISO/IEC 18004 Table 9 — Error Correction Level M, Versions 1..6 (all equal-size blocks).
    private val SPECS_M = listOf(
        VersionSpec(version = 1, size = 21, dataCodewords = 16, numBlocks = 1, ecPerBlock = 10, alignCenter = -1),
        VersionSpec(version = 2, size = 25, dataCodewords = 28, numBlocks = 1, ecPerBlock = 16, alignCenter = 18),
        VersionSpec(version = 3, size = 29, dataCodewords = 44, numBlocks = 1, ecPerBlock = 26, alignCenter = 22),
        VersionSpec(version = 4, size = 33, dataCodewords = 64, numBlocks = 2, ecPerBlock = 18, alignCenter = 26),
        VersionSpec(version = 5, size = 37, dataCodewords = 86, numBlocks = 2, ecPerBlock = 24, alignCenter = 30),
        VersionSpec(version = 6, size = 41, dataCodewords = 108, numBlocks = 4, ecPerBlock = 16, alignCenter = 34),
    )

    // GF(256) exp/log lookup tables with primitive polynomial x^8 + x^4 + x^3 + x^2 + 1 (0x11D)
    private val gfExp = IntArray(512)
    private val gfLog = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            gfExp[i] = x
            gfLog[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) {
            gfExp[i] = gfExp[i - 255]
        }
    }

    fun encode(text: String): QrMatrix {
        val payload = text.toByteArray(StandardCharsets.UTF_8)
        // Byte mode header is 4 bits (mode 0100) + 8 bits (length) = 12 bits -> 2 bytes overhead
        val spec = SPECS_M.firstOrNull { payload.size <= it.dataCodewords - 2 }
            ?: throw IllegalArgumentException("QR payload too long (${payload.size} bytes, max 106)")

        val dataCodewords = buildDataCodewords(payload, spec.dataCodewords)
        val finalBytes = interleaveWithEcc(dataCodewords, spec.numBlocks, spec.ecPerBlock)

        val size = spec.size
        val isFunction = BooleanArray(size * size)
        val baseModules = BooleanArray(size * size)

        drawFunctionPatterns(baseModules, isFunction, spec)
        placeDataBits(baseModules, isFunction, size, finalBytes)

        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestModules = baseModules

        for (mask in 0 until 8) {
            val candidate = baseModules.copyOf()
            applyMask(candidate, isFunction, size, mask)
            drawFormatBits(candidate, size, mask)
            val penalty = computePenalty(candidate, size)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
                bestModules = candidate
            }
        }
        // Keep bestMask referenced cleanly
        check(bestMask in 0..7)
        return QrMatrix(size = size, version = spec.version, modules = bestModules)
    }

    private fun buildDataCodewords(payload: ByteArray, capacityBytes: Int): IntArray {
        val bits = ArrayList<Int>(capacityBytes * 8)
        fun appendBits(value: Int, bitCount: Int) {
            for (i in (bitCount - 1) downTo 0) {
                bits.add((value ushr i) and 1)
            }
        }
        // Mode indicator: Byte (0100)
        appendBits(0b0100, 4)
        // Character count indicator (8 bits for Versions 1..9)
        appendBits(payload.size, 8)
        for (b in payload) {
            appendBits(b.toInt() and 0xFF, 8)
        }
        val capacityBits = capacityBytes * 8
        // Terminator: up to 4 zero bits
        val termBits = minOf(4, capacityBits - bits.size)
        repeat(termBits) { bits.add(0) }
        // Pad to byte boundary
        while (bits.size % 8 != 0) bits.add(0)

        val result = IntArray(capacityBytes)
        val byteCount = bits.size / 8
        for (i in 0 until byteCount) {
            var v = 0
            for (j in 0 until 8) {
                v = (v shl 1) or bits[i * 8 + j]
            }
            result[i] = v
        }
        val padBytes = intArrayOf(0xEC, 0x11)
        var padIdx = 0
        for (i in byteCount until capacityBytes) {
            result[i] = padBytes[padIdx and 1]
            padIdx++
        }
        return result
    }

    private fun interleaveWithEcc(data: IntArray, numBlocks: Int, ecPerBlock: Int): IntArray {
        val blockSize = data.size / numBlocks
        val gen = rsGeneratorPoly(ecPerBlock)
        val dataBlocks = Array(numBlocks) { b ->
            data.copyOfRange(b * blockSize, (b + 1) * blockSize)
        }
        val ecBlocks = Array(numBlocks) { b ->
            rsComputeRemainder(dataBlocks[b], gen, ecPerBlock)
        }
        val out = IntArray(data.size + numBlocks * ecPerBlock)
        var idx = 0
        for (i in 0 until blockSize) {
            for (b in 0 until numBlocks) {
                out[idx++] = dataBlocks[b][i]
            }
        }
        for (i in 0 until ecPerBlock) {
            for (b in 0 until numBlocks) {
                out[idx++] = ecBlocks[b][i]
            }
        }
        return out
    }

    private fun gfMul(a: Int, b: Int): Int =
        if (a == 0 || b == 0) 0 else gfExp[gfLog[a] + gfLog[b]]

    private fun rsGeneratorPoly(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            val factor = gfExp[i]
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], factor)
            }
            poly = next
        }
        return poly
    }

    private fun rsComputeRemainder(data: IntArray, gen: IntArray, degree: Int): IntArray {
        val rem = IntArray(degree)
        for (b in data) {
            val factor = b xor rem[0]
            System.arraycopy(rem, 1, rem, 0, degree - 1)
            rem[degree - 1] = 0
            if (factor != 0) {
                for (j in 0 until degree) {
                    rem[j] = rem[j] xor gfMul(gen[j + 1], factor)
                }
            }
        }
        return rem
    }

    private fun drawFunctionPatterns(modules: BooleanArray, isFunc: BooleanArray, spec: VersionSpec) {
        val size = spec.size
        fun setFunc(r: Int, c: Int, dark: Boolean) {
            if (r in 0 until size && c in 0 until size) {
                modules[r * size + c] = dark
                isFunc[r * size + c] = true
            }
        }

        // 3 Finder patterns + white 1-module separators
        fun drawFinder(top: Int, left: Int) {
            for (dy in -1..7) {
                for (dx in -1..7) {
                    val r = top + dy
                    val c = left + dx
                    if (r !in 0 until size || c !in 0 until size) continue
                    val inBox = dy in 0..6 && dx in 0..6
                    val dist = maxOf(kotlin.math.abs(dy - 3), kotlin.math.abs(dx - 3))
                    setFunc(r, c, inBox && (dist == 0 || dist == 1 || dist == 3))
                }
            }
        }
        drawFinder(0, 0)
        drawFinder(0, size - 7)
        drawFinder(size - 7, 0)

        // Timing patterns (row 6 and col 6)
        for (i in 8 until size - 8) {
            val dark = (i % 2 == 0)
            setFunc(6, i, dark)
            setFunc(i, 6, dark)
        }

        // Alignment pattern for V2..V6
        if (spec.alignCenter > 0) {
            val center = spec.alignCenter
            for (dy in -2..2) {
                for (dx in -2..2) {
                    val dist = maxOf(kotlin.math.abs(dy), kotlin.math.abs(dx))
                    setFunc(center + dy, center + dx, dist != 1)
                }
            }
        }

        // Reserve format information strips + fixed dark module (4*v + 9, 8)
        for (i in 0..8) {
            if (i != 6) {
                setFunc(8, i, false)
                setFunc(i, 8, false)
            }
        }
        for (i in 0 until 8) {
            setFunc(8, size - 1 - i, false)
        }
        for (i in 0 until 7) {
            setFunc(size - 1 - i, 8, false)
        }
        setFunc(4 * spec.version + 9, 8, true)
    }

    private fun placeDataBits(modules: BooleanArray, isFunc: BooleanArray, size: Int, codewords: IntArray) {
        val totalBits = codewords.size * 8
        var bitIndex = 0
        var upward = true
        var col = size - 1
        while (col >= 1) {
            if (col == 6) col-- // Skip vertical timing column
            for (step in 0 until size) {
                val row = if (upward) size - 1 - step else step
                for (dx in 0..1) {
                    val c = col - dx
                    if (!isFunc[row * size + c]) {
                        val dark = if (bitIndex < totalBits) {
                            val byteVal = codewords[bitIndex ushr 3]
                            ((byteVal ushr (7 - (bitIndex and 7))) and 1) != 0
                        } else {
                            false
                        }
                        modules[row * size + c] = dark
                        bitIndex++
                    }
                }
            }
            upward = !upward
            col -= 2
        }
    }

    private fun applyMask(modules: BooleanArray, isFunc: BooleanArray, size: Int, mask: Int) {
        for (r in 0 until size) {
            for (c in 0 until size) {
                val idx = r * size + c
                if (isFunc[idx]) continue
                val invert = when (mask) {
                    0 -> (r + c) % 2 == 0
                    1 -> r % 2 == 0
                    2 -> c % 3 == 0
                    3 -> (r + c) % 3 == 0
                    4 -> ((r / 2) + (c / 3)) % 2 == 0
                    5 -> ((r * c) % 2) + ((r * c) % 3) == 0
                    6 -> (((r * c) % 2) + ((r * c) % 3)) % 2 == 0
                    7 -> (((r + c) % 2) + ((r * c) % 3)) % 2 == 0
                    else -> false
                }
                if (invert) modules[idx] = !modules[idx]
            }
        }
    }

    internal fun computeFormatBitsLevelM(mask: Int): Int {
        // EC Level M indicator = 0b00; 5-bit format data = (0b00 << 3) | mask
        val data = mask and 0x7
        var rem = data shl 10
        for (i in 14 downTo 10) {
            if ((rem ushr i) and 1 != 0) {
                rem = rem xor (0x537 shl (i - 10))
            }
        }
        return ((data shl 10) or rem) xor 0x5412
    }

    private fun drawFormatBits(modules: BooleanArray, size: Int, mask: Int) {
        val bits = computeFormatBitsLevelM(mask)
        fun bit(pos: Int): Boolean = ((bits ushr pos) and 1) != 0

        // Copy 1: around top-left finder (bit 14 -> (8,0) .. bit 0 -> (0,8))
        for (c in 0..5) modules[8 * size + c] = bit(14 - c)
        modules[8 * size + 7] = bit(8)
        modules[8 * size + 8] = bit(7)
        modules[7 * size + 8] = bit(6)
        for (r in 5 downTo 0) modules[r * size + 8] = bit(r)

        // Copy 2: bottom-left vertical (bit 14..8) + top-right horizontal (bit 7..0)
        for (i in 0..6) modules[(size - 1 - i) * size + 8] = bit(14 - i)
        for (i in 0..7) modules[8 * size + (size - 8 + i)] = bit(7 - i)
    }

    private fun computePenalty(modules: BooleanArray, size: Int): Int {
        var penalty = 0
        // N1: adjacent same-color modules in rows & columns (>= 5 in a row)
        for (r in 0 until size) {
            var runColor = modules[r * size]
            var runLen = 1
            for (c in 1 until size) {
                val cur = modules[r * size + c]
                if (cur == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = cur
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        for (c in 0 until size) {
            var runColor = modules[c]
            var runLen = 1
            for (r in 1 until size) {
                val cur = modules[r * size + c]
                if (cur == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = cur
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }

        // N2: 2x2 same-color blocks
        for (r in 0 until size - 1) {
            for (c in 0 until size - 1) {
                val v = modules[r * size + c]
                if (v == modules[r * size + c + 1] &&
                    v == modules[(r + 1) * size + c] &&
                    v == modules[(r + 1) * size + c + 1]
                ) {
                    penalty += 3
                }
            }
        }

        // N4: dark ratio balance
        var darkCount = 0
        for (m in modules) if (m) darkCount++
        val total = size * size
        val k = kotlin.math.abs(darkCount * 20 - total * 10) / total
        penalty += k * 10
        return penalty
    }
}
