package dev.andreicosovan.tempustrace.sync.auth

/** AES-GCM style authenticated encryption used to wrap the session file. */
interface AeadCipher {
    fun encrypt(plaintext: ByteArray): EncryptedBlob
    fun decrypt(blob: EncryptedBlob): ByteArray
}

class EncryptedBlob(
    val iv: ByteArray,
    val ciphertext: ByteArray
)
