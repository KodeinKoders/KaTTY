package app.katty.core

/**
 * BLAKE2b with a digest of 64 bytes and no key (RFC 7693), which the JDK does not have: minisign signs the BLAKE2b-512 of a file, and KaTTY
 * checks the archives of Linux with it. [update] takes the bytes as they come, so that a file is hashed without being in memory.
 */
internal class Blake2b512 {
    private val h = IV.copyOf().also { it[0] = it[0] xor PARAMETERS }
    private val block = ByteArray(BLOCK_BYTES)
    private var filled = 0

    // The number of bytes hashed so far, on 128 bits.
    private var countLow = 0L
    private var countHigh = 0L
    private var finished = false

    fun update(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Blake2b512 {
        check(!finished) { "The digest was already read" }
        var from = offset
        var left = length
        while (left > 0) {
            // A full block is compressed only once more bytes come: the last block is compressed as the last one, even when it is full.
            if (filled == BLOCK_BYTES) {
                count(BLOCK_BYTES)
                compress(last = false)
                filled = 0
            }
            val taken = minOf(left, BLOCK_BYTES - filled)
            System.arraycopy(bytes, from, block, filled, taken)
            filled += taken
            from += taken
            left -= taken
        }
        return this
    }

    fun digest(): ByteArray {
        check(!finished) { "The digest was already read" }
        finished = true
        count(filled)
        block.fill(0, filled, BLOCK_BYTES)
        compress(last = true)
        return ByteArray(DIGEST_BYTES) { (h[it / 8] ushr (8 * (it % 8))).toByte() }
    }

    private fun count(bytes: Int) {
        countLow += bytes
        if (java.lang.Long.compareUnsigned(countLow, bytes.toLong()) < 0) countHigh++
    }

    private fun compress(last: Boolean) {
        val m = LongArray(16) { word ->
            var value = 0L
            for (byte in 7 downTo 0) value = (value shl 8) or (block[word * 8 + byte].toLong() and 0xff)
            value
        }
        val v = LongArray(16)
        h.copyInto(v)
        IV.copyInto(v, 8)
        v[12] = v[12] xor countLow
        v[13] = v[13] xor countHigh
        if (last) v[14] = v[14].inv()
        for (round in 0 until ROUNDS) {
            val s = SIGMA[round % SIGMA.size]
            mix(v, 0, 4, 8, 12, m[s[0]], m[s[1]])
            mix(v, 1, 5, 9, 13, m[s[2]], m[s[3]])
            mix(v, 2, 6, 10, 14, m[s[4]], m[s[5]])
            mix(v, 3, 7, 11, 15, m[s[6]], m[s[7]])
            mix(v, 0, 5, 10, 15, m[s[8]], m[s[9]])
            mix(v, 1, 6, 11, 12, m[s[10]], m[s[11]])
            mix(v, 2, 7, 8, 13, m[s[12]], m[s[13]])
            mix(v, 3, 4, 9, 14, m[s[14]], m[s[15]])
        }
        for (i in 0 until 8) h[i] = h[i] xor v[i] xor v[i + 8]
    }

    private fun mix(v: LongArray, a: Int, b: Int, c: Int, d: Int, x: Long, y: Long) {
        v[a] = v[a] + v[b] + x
        v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 32)
        v[c] = v[c] + v[d]
        v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 24)
        v[a] = v[a] + v[b] + y
        v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 16)
        v[c] = v[c] + v[d]
        v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 63)
    }

    private companion object {
        const val BLOCK_BYTES = 128
        const val DIGEST_BYTES = 64
        const val ROUNDS = 12

        // The first word of the parameter block: a digest of 64 bytes, no key, a fanout and a depth of 1.
        const val PARAMETERS = 0x01010000L or DIGEST_BYTES.toLong()

        // The first 64 bits of the fractional parts of the square roots of the first eight primes, as SHA-512's.
        val IV = ulongArrayOf(
            0x6a09e667f3bcc908uL, 0xbb67ae8584caa73buL, 0x3c6ef372fe94f82buL, 0xa54ff53a5f1d36f1uL,
            0x510e527fade682d1uL, 0x9b05688c2b3e6c1fuL, 0x1f83d9abfb41bd6buL, 0x5be0cd19137e2179uL,
        ).map { it.toLong() }.toLongArray()

        val SIGMA = arrayOf(
            intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15),
            intArrayOf(14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3),
            intArrayOf(11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4),
            intArrayOf(7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8),
            intArrayOf(9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13),
            intArrayOf(2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9),
            intArrayOf(12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11),
            intArrayOf(13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10),
            intArrayOf(6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5),
            intArrayOf(10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0),
        )
    }
}
