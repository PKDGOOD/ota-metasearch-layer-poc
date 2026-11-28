package io.github.pkdgood.metasearchlayer.mocksupplier.dialect.a

import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.time.Clock
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * 방언 A의 인증. `X-Signature`는 `HMAC-SHA256(secret, "{timestamp}\n{HTTP 메서드}\n{경로}")`의 16진수 소문자이고
 * `X-Timestamp`(epoch 초)가 서버 시각과 300초 넘게 다르면 거부한다.
 */
@Component
class SignatureVerifier(private val clock: Clock) {
    fun verify(secret: String, request: HttpServletRequest): Boolean {
        val timestamp = request.getHeader(TIMESTAMP)?.toLongOrNull() ?: return false
        val signature = request.getHeader(SIGNATURE) ?: return false
        if (abs(clock.millis() / 1000 - timestamp) > MAX_SKEW_SECONDS) return false
        val expected = sign(secret, timestamp, request.method, request.requestURI)
        return MessageDigest.isEqual(expected.toByteArray(), signature.toByteArray())
    }

    companion object {
        const val TIMESTAMP = "X-Timestamp"
        const val SIGNATURE = "X-Signature"
        const val MAX_SKEW_SECONDS = 300L

        fun sign(secret: String, timestampSec: Long, method: String, path: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            return mac.doFinal("$timestampSec\n$method\n$path".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }
    }
}
