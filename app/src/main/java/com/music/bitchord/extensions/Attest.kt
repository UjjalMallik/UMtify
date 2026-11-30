/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/extensions/src/main/kotlin/app/myspoti/extensions/Attest.kt, GPL-3.0.
 */
package com.music.bitchord.extensions

import kotlinx.serialization.Serializable

interface Attestation {
    fun enroll(extensionId: String, challenge: ByteArray): Enrollment
    fun publicKey(extensionId: String): String?
    fun sign(extensionId: String, data: ByteArray): String
    fun reset(extensionId: String)

    companion object {
        fun alias(extensionId: String) = "myspoti.ext.attest.$extensionId"
        const val MAX_CHALLENGE_BYTES = 128
        const val MAX_SIGN_BYTES = 64 * 1024
    }
}

@Serializable
data class Enrollment(val publicKey: String, val certChain: List<String>)
