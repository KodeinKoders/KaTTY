package app.katty.core

import java.io.ByteArrayInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MinisignTest {
    private fun resource(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/app/katty/core/minisign/$name")) { "no $name" }.use { it.readBytes() }

    private fun text(name: String) = String(resource(name), Charsets.UTF_8)

    // A key made for these tests (`minisign -G -E -W`, minisign 2.0.1), which signed the files beside it.
    private val key = MinisignPublicKey.parse(text("test.pub").lines()[1])

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun blake2bGivesTheDigestsOfPythonsHashlib() {
        // hashlib.blake2b of the bytes (i * 7 + 3) % 256, around the 128 bytes of a block.
        val expected = mapOf(
            0 to "786a02f742015903c6c6fd852552d272912f4740e15847618a86e217f71f5419d25e1031afee585313896444934eb04b903a685b1448b755d56f701afe9be2ce",
            1 to "4fe4da61bcc756071b226843361d74944c72245d23e8245ea678c13fdcd7fe2ae529cf999ad99cc24f7a73416a18ba53e76c0afef83b16a568b12fbfc1a2674d",
            127 to "71546bbf9110ad184cc60f2eb120fcfd9b4dbbca7a7f1270045b8a23a6a4f4330f65c1f030dd2f5fabc6c57617242c37cf427bd90407fac5b9deffd3ae888c39",
            128 to "2d9e329f42afa3601d646692b81c13e87fcaff5bf15972e9813d7373cb6d181f9599f4d513d4af4fd6ebd37497aceb29aba5ee23ed764d8510b552bd088814fb",
            129 to "47889df9eb4d717afc5019df5c6a83df00a0b8677395e078cd5778ace0f338a618e68b7d9afb065d9e6a01ccd31d109447e7fae771c3ee3e105709194122ba2b",
            255 to "1a5199ac66a00e8a87ad1c7fbad30b33137dd8312bf6d98602dacf8f40ea2cb623a7fbc63e5a6bfa434d337ae7da5ca1a52502a215a3fe0297a151be85d88789",
            256 to "91019c558584980249ca43eceed27e19f1c3c24161b93eed1eee2a6a774f60bf8a81b43750870bee1698feac9c5336ae4d5c842e7ead159bf3916387e8ded9ae",
            1025 to "708ce7008399bacd667335550e552be87bfbc879d3c95b3bb4a49945122234f3fd70f118e85e1325643d19578d85dc7ae2c55bc0252f5b00b18716a68aad8bcd",
        )
        for ((length, digest) in expected) {
            val bytes = ByteArray(length) { ((it * 7 + 3) % 256).toByte() }
            assertEquals(digest, hex(Blake2b512().update(bytes).digest()), "$length bytes at once")
            // The same, given in pieces that cut the blocks anywhere.
            val pieces = Blake2b512()
            var at = 0
            var size = 1
            while (at < length) {
                val taken = minOf(size, length - at)
                pieces.update(bytes, at, taken)
                at += taken
                size = size * 3 % 200 + 1
            }
            assertEquals(digest, hex(pieces.digest()), "$length bytes in pieces")
        }
        // RFC 7693, appendix A.
        assertEquals(
            "ba80a53f981c4d0d6a2797b69f12f6e94c212f14685ac4b74b12bb6fdbffa2d17d87c5392aab792dc252d5de4533cc9518d38aa8dbf1925ab92386edd4009923",
            hex(Blake2b512().update("abc".toByteArray()).digest()),
        )
    }

    @Test
    fun aSignatureOfMinisignIsVerifiedAndGivesItsTrustedComment() {
        val archive = "KaTTY-1.2.3-linux-x64.tar.gz"
        assertEquals(archive, verifyMinisign(ByteArrayInputStream(resource(archive)), text("$archive.minisig"), key))
        // Several blocks of BLAKE2b.
        assertEquals("blocks", verifyMinisign(ByteArrayInputStream(resource("blocks.bin")), text("blocks.bin.minisig"), key))
    }

    @Test
    fun whatTheSignatureDoesNotSayIsRefused() {
        val archive = "KaTTY-1.2.3-linux-x64.tar.gz"
        val signature = text("$archive.minisig")
        val content = resource(archive)

        val changed = content.copyOf().also { it[0] = (it[0] + 1).toByte() }
        assertEquals("the signature does not match the file", assertFailsWith<MinisignException> {
            verifyMinisign(ByteArrayInputStream(changed), signature, key)
        }.message)

        // A trusted comment of another file, with this file's signature.
        val comment = signature.replace("trusted comment: $archive", "trusted comment: KaTTY-9.9.9-linux-x64.tar.gz")
        assertEquals("the signature of the trusted comment does not match", assertFailsWith<MinisignException> {
            verifyMinisign(ByteArrayInputStream(content), comment, key)
        }.message)

        // Another key: KaTTY's own.
        assertEquals("the signature is not of KaTTY's key", assertFailsWith<MinisignException> {
            verifyMinisign(ByteArrayInputStream(content), signature, MinisignPublicKey.parse(KATTY_LINUX_SIGNING_KEY))
        }.message)

        assertEquals("the signature is in the legacy format of minisign", assertFailsWith<MinisignException> {
            verifyMinisign(ByteArrayInputStream(resource("blocks.bin")), text("blocks.legacy.minisig"), key)
        }.message)

        assertFailsWith<MinisignException> { verifyMinisign(ByteArrayInputStream(content), "not a signature", key) }
        // An SLH-DSA key of minisign 2.0 (minisign's own, from its README).
        assertFailsWith<MinisignException> { MinisignPublicKey.parse("U0ydTozIP3s57PgrY/1q9ZDA1h28+6Yg2Omth5KCXI18cSA/YcLZe3ks") }
    }

    @Test
    fun theKeyOfTheReleasesIsOneOfMinisign() {
        MinisignPublicKey.parse(KATTY_LINUX_SIGNING_KEY)
    }
}
