package com.openmipo.hub.core

import java.security.SecureRandom
import java.util.Locale

/**
 * Pure-Kotlin LAN Web Admin (`:8080`) security primitives aligned with
 * `contracts/local_admin_api_v1.yaml`:
 * - DNS Rebinding defense (`HostValidator`)
 * - CSRF defense (`CsrfValidator`: `X-OpenMipo-Request: 1` + `Origin` host match)
 * - PIN brute-force rate-limit lockout (`PinRateLimiter`: 5 attempts -> 300s `429 Retry-After`)
 * - Opaque random `HttpOnly; SameSite=Strict` session cookies (`SessionManager`)
 */
object HostValidator {
    fun normalizeHost(headerValue: String?): String {
        val raw = headerValue?.trim()?.lowercase(Locale.US).orEmpty()
        if (raw.isEmpty()) return ""
        val withoutScheme = raw.removePrefix("http://").removePrefix("https://").substringBefore('/')
        return if (withoutScheme.startsWith('[')) {
            withoutScheme.substringBefore(']') + "]"
        } else {
            withoutScheme.substringBefore(':')
        }
    }

    fun isAllowedHost(hostHeader: String?, allowedHosts: Set<String>): Boolean {
        val host = normalizeHost(hostHeader)
        if (host.isEmpty()) return false
        val normalizedAllowed = allowedHosts.map { normalizeHost(it) }.filter { it.isNotEmpty() }.toSet()
        return host in normalizedAllowed
    }
}

object CsrfValidator {
    const val HEADER_NAME = "X-OpenMipo-Request"
    const val EXPECTED_VALUE = "1"

    fun isAllowedMutation(
        csrfHeader: String?,
        originHeader: String?,
        allowedHosts: Set<String>,
    ): Boolean {
        if (csrfHeader?.trim() != EXPECTED_VALUE) return false
        val origin = originHeader?.trim().orEmpty()
        if (origin.isNotEmpty() && origin != "null") {
            if (!HostValidator.isAllowedHost(origin, allowedHosts)) return false
        }
        return true
    }
}

sealed class PinAttemptResult {
    data object Allowed : PinAttemptResult()
    data class LockedOut(val retryAfterSeconds: Long) : PinAttemptResult()
}

class PinRateLimiter(
    private val maxAttempts: Int = 5,
    private val baseLockoutSeconds: Long = 300L,
    private val clockSec: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    private data class ClientState(
        var failedCount: Int = 0,
        var lockedUntilSec: Long = 0L,
    )

    private val clients = mutableMapOf<String, ClientState>()

    @Synchronized
    fun checkAllowed(clientIp: String): PinAttemptResult {
        val now = clockSec()
        val st = clients[clientIp] ?: return PinAttemptResult.Allowed
        return if (st.lockedUntilSec > now) {
            PinAttemptResult.LockedOut(retryAfterSeconds = (st.lockedUntilSec - now).coerceAtLeast(1L))
        } else {
            PinAttemptResult.Allowed
        }
    }

    @Synchronized
    fun recordFailure(clientIp: String): PinAttemptResult {
        val now = clockSec()
        val st = clients.getOrPut(clientIp) { ClientState() }
        st.failedCount += 1
        return if (st.failedCount >= maxAttempts) {
            st.lockedUntilSec = now + baseLockoutSeconds
            st.failedCount = 0
            PinAttemptResult.LockedOut(retryAfterSeconds = baseLockoutSeconds)
        } else {
            PinAttemptResult.Allowed
        }
    }

    @Synchronized
    fun recordSuccess(clientIp: String) {
        clients.remove(clientIp)
    }
}

class SessionManager(
    private val ttlSeconds: Long = 24L * 3600L,
    private val clockSec: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    private val rng = SecureRandom()
    private val sessions = mutableMapOf<String, Long>()

    @Synchronized
    fun createSession(): String {
        val bytes = ByteArray(24)
        rng.nextBytes(bytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        sessions[token] = clockSec() + ttlSeconds
        return token
    }

    @Synchronized
    fun validateCookieHeader(cookieHeader: String?): Boolean {
        val token = extractCookieToken(cookieHeader) ?: return false
        val expiresAt = sessions[token] ?: return false
        if (clockSec() >= expiresAt) {
            sessions.remove(token)
            return false
        }
        return true
    }

    @Synchronized
    fun invalidateCookieHeader(cookieHeader: String?) {
        val token = extractCookieToken(cookieHeader) ?: return
        sessions.remove(token)
    }

    fun buildSetCookieHeader(token: String): String =
        "$COOKIE_NAME=$token; Path=/; HttpOnly; SameSite=Strict; Max-Age=$ttlSeconds"

    fun buildClearCookieHeader(): String =
        "$COOKIE_NAME=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0"

    private fun extractCookieToken(cookieHeader: String?): String? {
        if (cookieHeader.isNullOrBlank()) return null
        return cookieHeader.split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("$COOKIE_NAME=") }
            ?.substringAfter('=')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    companion object {
        const val COOKIE_NAME = "openmipo_session"
    }
}

/**
 * Manages short-lived, cryptographically random LAN QR auto-login tokens so family members
 * can scan the Hub phone's screen with their own primary phone to open Web Admin without typing a PIN.
 */
class QrLoginTokenManager(
    private val ttlSeconds: Long = 15L * 60L,
    private val clockSec: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    private val rng = SecureRandom()
    private var currentToken: String = ""
    private var expiresAtSec: Long = 0L

    @Synchronized
    fun getOrRotateToken(): String {
        val now = clockSec()
        if (currentToken.isBlank() || now >= expiresAtSec - 60L) {
            return rotateToken()
        }
        return currentToken
    }

    @Synchronized
    fun rotateToken(): String {
        val bytes = ByteArray(12) // 24 hex chars — compact for Version 3/4 QR code, 96 bits entropy
        rng.nextBytes(bytes)
        currentToken = bytes.joinToString("") { "%02x".format(it) }
        expiresAtSec = clockSec() + ttlSeconds
        return currentToken
    }

    @Synchronized
    fun verifyToken(candidate: String?): Boolean {
        val clean = candidate?.trim().orEmpty()
        if (clean.isEmpty() || currentToken.isEmpty()) return false
        if (clockSec() >= expiresAtSec) return false
        return constantTimeEquals(clean, currentToken)
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }
}
