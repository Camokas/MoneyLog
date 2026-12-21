package dev.moneylog.net

import dev.moneylog.core.tr
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class WrongPassword : Exception(
    tr("неверный пароль: копия в Dropbox зашифрована другим", "wrong password: the copy in Dropbox uses another one"),
)

/**
 * The key a password becomes. Everything the app puts into Dropbox is sealed with it on the
 * phone, so Dropbox holds nothing it could read.
 *
 * Key: PBKDF2-HMAC-SHA256 over the password, with a random salt shared by one cloud copy.
 * File: "MLOGENC1", iterations (4 bytes), salt (16), nonce (12), then AES-256-GCM of the
 * content. The header and the file's logical name are authenticated with it, so a changed,
 * cut or swapped file does not open. Photo names in the cloud are keyed hashes.
 *
 * The password is never stored; the phone keeps this key.
 */
class CloudKey private constructor(
    private val salt: ByteArray,
    private val iterations: Int,
    private val secret: ByteArray,
) {
    /** What a sealed file says about the key that sealed it. */
    class Header(val salt: ByteArray, val iterations: Int)

    private val contentKey = mac(secret, "moneylog.content")
    private val nameKey = mac(secret, "moneylog.names")

    /** Where this key's photos live; derived from the salt, which is not secret. */
    val photoFolder: String get() = "/enc-" + hex(salt).take(16)

    fun photoName(name: String): String = hex(mac(nameKey, name.lowercase())).take(40)

    fun fits(header: Header): Boolean = iterations == header.iterations && salt.contentEquals(header.salt)

    private fun cipher(mode: Int, header: ByteArray, label: String): Cipher {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val nonce = header.copyOfRange(HEADER - NONCE, HEADER)
        cipher.init(mode, SecretKeySpec(contentKey, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(header)
        cipher.updateAAD(label.toByteArray(Charsets.UTF_8))
        return cipher
    }

    fun seal(label: String, content: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE).also { SecureRandom().nextBytes(it) }
        val header = ByteBuffer.allocate(HEADER).put(MAGIC).putInt(iterations).put(salt).put(nonce).array()
        return header + cipher(Cipher.ENCRYPT_MODE, header, label).doFinal(content)
    }

    /** The content, or null when this key did not seal exactly this file under this name. */
    fun open(label: String, sealed: ByteArray): ByteArray? {
        if (header(sealed)?.let { fits(it) } != true) return null
        return try {
            cipher(Cipher.DECRYPT_MODE, sealed.copyOf(HEADER), label).doFinal(sealed, HEADER, sealed.size - HEADER)
        } catch (e: GeneralSecurityException) {
            null
        }
    }

    fun encode(): String {
        val base64 = Base64.getEncoder()
        return "$iterations:${base64.encodeToString(salt)}:${base64.encodeToString(secret)}"
    }

    companion object {
        const val MIN_PASSWORD = 8
        const val LEDGER_LABEL = "ledger"

        /** As recommended for PBKDF2-HMAC-SHA256; about a second on a phone, once. */
        private const val ITERATIONS = 600_000

        /** A file may not demand less work than is safe, or so much that the phone hangs. */
        private val ACCEPTED = 100_000..5_000_000

        private val MAGIC = "MLOGENC1".toByteArray(Charsets.US_ASCII)
        private const val SALT = 16
        private const val NONCE = 12
        private const val HEADER = 8 + 4 + SALT + NONCE
        private const val TAG_BITS = 128

        fun photoLabel(name: String) = "photo:${name.lowercase()}"

        private fun hex(data: ByteArray) = data.joinToString("") { "%02x".format(it) }

        private fun mac(key: ByteArray, text: String): ByteArray = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(text.toByteArray(Charsets.UTF_8))
        }

        /** The same letters typed on another keyboard must give the same key. */
        private fun normalised(password: String) = Normalizer.normalize(password.trim(), Normalizer.Form.NFC)

        fun acceptable(password: String): Boolean = normalised(password).length >= MIN_PASSWORD

        private fun derive(password: String, salt: ByteArray, iterations: Int): CloudKey {
            val spec = PBEKeySpec(normalised(password).toCharArray(), salt, iterations, 256)
            try {
                val secret = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
                return CloudKey(salt, iterations, secret)
            } finally {
                spec.clearPassword()
            }
        }

        /** A new key with its own salt. */
        fun create(password: String): CloudKey =
            derive(password, ByteArray(SALT).also { SecureRandom().nextBytes(it) }, ITERATIONS)

        /** The key an existing file was sealed with, if [password] is the right one. */
        fun derive(password: String, header: Header): CloudKey = derive(password, header.salt, header.iterations)

        /** Null for anything that is not a sealed file. */
        fun header(content: ByteArray): Header? {
            if (content.size < HEADER + TAG_BITS / 8) return null
            if (!content.copyOf(MAGIC.size).contentEquals(MAGIC)) return null
            val buffer = ByteBuffer.wrap(content, MAGIC.size, 4 + SALT)
            val iterations = buffer.getInt()
            if (iterations !in ACCEPTED) return null
            return Header(ByteArray(SALT).also { buffer.get(it) }, iterations)
        }

        fun decode(text: String): CloudKey? = try {
            val (iterations, salt, secret) = text.split(':')
            CloudKey(Base64.getDecoder().decode(salt), iterations.toInt(), Base64.getDecoder().decode(secret))
        } catch (e: RuntimeException) {
            null
        }
    }
}
