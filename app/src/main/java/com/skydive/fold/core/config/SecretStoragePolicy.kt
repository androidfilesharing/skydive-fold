package com.skydive.fold.core.config

/**
 * Fail-closed secret persistence rules used by [KeystoreSecretBox] and unit tests.
 * Encryption failures never produce a plaintext fallback value.
 */
object SecretStoragePolicy {

    const val ENCRYPTION_FAILED = ""

    fun persistableCiphertext(encryptResult: Result<String>): String {
        val value = encryptResult.getOrNull()
        return if (value.isNullOrBlank() || !value.startsWith("enc:v1:")) {
            ENCRYPTION_FAILED
        } else {
            value
        }
    }

    fun shouldRefusePlaintextWrite(stored: String): Boolean =
        stored.isNotBlank() && !stored.startsWith("enc:v1:")
}
