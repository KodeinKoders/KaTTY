package app.katty.core

import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * The public key that the release signs the archives of Linux with (`minisign -G -E`): what an archive must be signed by for KaTTY to update
 * itself from it. Its secret key is the organization's secret `LINUX_MINISIGN_KEY`.
 */
public const val KATTY_LINUX_SIGNING_KEY: String = "RWTgQbdehnIEUQNqPqoz/odB7XVKttPNOU83+MgHa6+wYUk9qKt0UHQ4"

/** A signature that is not valid, or not of the key: what it signs is not taken. */
public class MinisignException(message: String) : Exception(message)

/**
 * An Ed25519 public key of minisign: the base64 of `Ed`, its id (8 bytes) and the key (32 bytes), the second line of a `.pub` file. minisign 2.0's
 * other keys (SLH-DSA, `U0…`) are not read: the JDK cannot verify them.
 */
public class MinisignPublicKey private constructor(internal val id: ByteArray, internal val key: PublicKey) {
    public companion object {
        // What X.509 puts before the 32 bytes of an Ed25519 key (RFC 8410): the JDK reads a raw key in no other form.
        private val X509_PREFIX = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00)

        public fun parse(text: String): MinisignPublicKey {
            val bytes = decode(text.trim(), "the public key")
            if (bytes.size != 42 || bytes[0] != 'E'.code.toByte() || bytes[1] != 'd'.code.toByte()) {
                throw MinisignException("the public key is not an Ed25519 key of minisign")
            }
            val key = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(X509_PREFIX + bytes.copyOfRange(10, 42)))
            return MinisignPublicKey(bytes.copyOfRange(2, 10), key)
        }
    }
}

/**
 * Checks that [signature], the text of a `.minisig` file, is [key]'s signature of [content] in the hashed format (Ed25519 over the BLAKE2b-512
 * of the content, what minisign makes by default since 0.10), and of its trusted comment, which it returns. The legacy format (Ed25519 over the
 * content itself) is refused: minisign says it is to go, and verifying it would hold the whole content in memory.
 */
public fun verifyMinisign(content: InputStream, signature: String, key: MinisignPublicKey): String {
    val lines = signature.lines().map { it.removeSuffix("\r") }.filter { it.isNotEmpty() }
    if (lines.size != 4 || !lines[0].startsWith("untrusted comment:") || !lines[2].startsWith(TRUSTED_PREFIX)) {
        throw MinisignException("the signature is not a signature of minisign")
    }
    val signed = decode(lines[1], "the signature")
    if (signed.size != 74) throw MinisignException("the signature is not a signature of minisign")
    when (String(signed, 0, 2, Charsets.US_ASCII)) {
        "ED" -> Unit
        "Ed" -> throw MinisignException("the signature is in the legacy format of minisign")
        else -> throw MinisignException("the signature is not an Ed25519 signature of minisign")
    }
    if (!signed.copyOfRange(2, 10).contentEquals(key.id)) throw MinisignException("the signature is not of KaTTY's key")
    val fileSignature = signed.copyOfRange(10, 74)

    val hash = Blake2b512()
    val buffer = ByteArray(1 shl 16)
    while (true) {
        val read = content.read(buffer)
        if (read < 0) break
        hash.update(buffer, 0, read)
    }
    if (!ed25519Verifies(key.key, hash.digest(), fileSignature)) throw MinisignException("the signature does not match the file")

    // The trusted comment is signed with the signature of the file, so that it cannot be taken from another one.
    val trusted = lines[2].removePrefix(TRUSTED_PREFIX)
    val global = decode(lines[3], "the signature of the comment")
    if (global.size != 64 || !ed25519Verifies(key.key, fileSignature + trusted.toByteArray(Charsets.UTF_8), global)) {
        throw MinisignException("the signature of the trusted comment does not match")
    }
    return trusted
}

/** [verifyMinisign] of the file [file]. */
public fun verifyMinisign(file: Path, signature: String, key: MinisignPublicKey): String =
    try {
        Files.newInputStream(file).use { verifyMinisign(it, signature, key) }
    } catch (e: IOException) {
        throw MinisignException("${file.fileName} could not be read: ${e.message}")
    }

private const val TRUSTED_PREFIX = "trusted comment: "

private fun ed25519Verifies(key: PublicKey, message: ByteArray, signature: ByteArray): Boolean =
    Signature.getInstance("Ed25519").run {
        initVerify(key)
        update(message)
        try {
            verify(signature)
        } catch (_: java.security.SignatureException) {
            false
        }
    }

private fun decode(text: String, what: String): ByteArray =
    try {
        Base64.getDecoder().decode(text)
    } catch (_: IllegalArgumentException) {
        throw MinisignException("$what is not base64")
    }
