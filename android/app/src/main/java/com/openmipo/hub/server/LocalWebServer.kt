package com.openmipo.hub.server

import com.openmipo.hub.core.CsrfValidator
import com.openmipo.hub.core.HostValidator
import com.openmipo.hub.core.PinAttemptResult
import com.openmipo.hub.core.PinRateLimiter
import com.openmipo.hub.core.SessionManager
import com.openmipo.hub.util.MipoLog
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class WebResponse(
    val status: Int,
    val contentType: String,
    val body: ByteArray,
    val extraHeaders: Map<String, String> = emptyMap(),
) {
    companion object {
        fun json(status: Int, jsonBody: String, headers: Map<String, String> = emptyMap()): WebResponse =
            WebResponse(status, "application/json; charset=utf-8", jsonBody.toByteArray(StandardCharsets.UTF_8), headers)

        fun html(status: Int, htmlBody: String): WebResponse =
            WebResponse(status, "text/html; charset=utf-8", htmlBody.toByteArray(StandardCharsets.UTF_8))

        fun bytes(status: Int, contentType: String, data: ByteArray, headers: Map<String, String> = emptyMap()): WebResponse =
            WebResponse(status, contentType, data, headers)

        fun error(status: Int, code: String, message: String, headers: Map<String, String> = emptyMap()): WebResponse {
            val safeMsg = message.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ")
            return json(status, """{"error":"$code","message":"$safeMsg"}""", headers)
        }

        fun action(ok: Boolean, message: String, status: Int = 200): WebResponse {
            val safeMsg = message.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ")
            return json(status, """{"ok":$ok,"message":"$safeMsg"}""")
        }
    }
}

data class WebRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: String,
    val remoteIp: String,
) {
    fun header(name: String): String? = headers[name.lowercase(Locale.US)]
}

/**
 * Callback interface decoupling HTTP transport & security enforcement from Android framework services.
 */
interface WebAdminApiHandler {
    fun getStaticAsset(path: String): Pair<String, ByteArray>?
    fun verifyPin(pin: String): Boolean
    fun verifyQrToken(token: String): Boolean = false
    fun getStatusJson(): String
    fun getSnapshotJpeg(overlay: Boolean, sourceId: String? = null): ByteArray?
    fun getConfigJson(): String
    fun updateConfig(bodyJson: String): Pair<Boolean, String>
    fun getRulesYaml(): String = ""
    fun updateRules(rawText: String): Pair<Boolean, String> = false to "Not supported."
    fun resetRules(): Pair<Boolean, String> = false to "Not supported."
    fun getVerifyPrompt(): String = ""
    fun updateVerifyPrompt(rawText: String): Pair<Boolean, String> = false to "Not supported."
    fun resetVerifyPrompt(): Pair<Boolean, String> = false to "Not supported."
    fun getEventsJson(): String
    fun deleteEvent(eventId: String): Pair<Boolean, String> = false to "Not supported."
    fun clearAllEvents(): Pair<Boolean, String> = false to "Not supported."
    fun getEventCollageJpeg(eventId: String): ByteArray?
    fun getEventSequenceJson(eventId: String): String? = null
    fun getEventSequenceFrameJpeg(eventId: String, filename: String): ByteArray? = null
    fun saveFalsePositive(eventId: String): Pair<Boolean, String>
    fun getFalsePositivesJson(): String = """{"items":[]}"""
    fun getFalsePositiveJpeg(filename: String): ByteArray? = null
    fun deleteFalsePositive(filename: String): Pair<Boolean, String> = false to "Not supported."
    fun clearFalsePositives(): Pair<Boolean, String> = false to "Not supported."
    fun setEventStarred(eventId: String, starred: Boolean): Pair<Boolean, String>
    fun exportActivityJson(): String
    fun controlPause(): Pair<Boolean, String>
    fun controlResume(): Pair<Boolean, String>
    fun controlRestart(): Pair<Boolean, String>
    fun testAi(): Pair<Boolean, String>
    fun testPushover(): Pair<Boolean, String>
    fun testHeartbeat(): Pair<Boolean, String>
    fun testDigest(): Pair<Boolean, String>
    fun cloudRegister(bodyJson: String): Pair<Boolean, String> = false to "Not supported."
    fun cloudRefresh(): Pair<Boolean, String> = false to "Not supported."
    fun cloudCheckout(): Triple<Boolean, String, String?> = Triple(false, "Not supported.", null)
    fun getCloudPlansJson(): String = """{"ok":true,"enabled":false}"""
}

/**
 * Lightweight, zero-dependency embedded HTTP/1.1 LAN Web Admin server implementing
 * `contracts/local_admin_api_v1.yaml` with full security hardening:
 * - DNS Rebinding Host whitelist
 * - CSRF `X-OpenMipo-Request: 1` + `Origin` host match on mutations
 * - Per-IP PIN brute-force lockout (`429 Too Many Requests` + `Retry-After`)
 * - Random `HttpOnly; SameSite=Strict` session cookies
 */
class LocalWebServer(
    private val port: Int = DEFAULT_PORT,
    private val handler: WebAdminApiHandler,
    private val allowedHostsProvider: () -> Set<String>,
    private val pinRateLimiter: PinRateLimiter = PinRateLimiter(),
    private val sessionManager: SessionManager = SessionManager(),
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "MipoWebAdmin").apply { isDaemon = true }
    }

    val boundPort: Int
        get() = serverSocket?.localPort ?: port

    val isRunning: Boolean
        get() = running.get()

    fun start() {
        if (!running.compareAndSet(false, true)) return
        try {
            val ss = ServerSocket(port, 32, InetAddress.getByName("0.0.0.0"))
            serverSocket = ss
            MipoLog.i("LAN Web Admin listening on :${ss.localPort}")
            executor.submit {
                while (running.get()) {
                    try {
                        val client = ss.accept()
                        executor.submit { handleClient(client) }
                    } catch (_: Exception) {
                        if (!running.get()) break
                    }
                }
            }
        } catch (e: Exception) {
            running.set(false)
            MipoLog.w("LAN Web Admin failed to bind port $port: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        executor.shutdownNow()
        MipoLog.i("LAN Web Admin stopped.")
    }

    private fun handleClient(socket: Socket) {
        socket.soTimeout = 10_000
        socket.use { sock ->
            try {
                val input = BufferedInputStream(sock.getInputStream())
                val req = parseRequest(input, sock.inetAddress?.hostAddress ?: "unknown") ?: return
                val resp = dispatch(req)
                writeResponse(sock.getOutputStream(), resp)
            } catch (e: Exception) {
                MipoLog.d("WebAdmin client error: ${e.javaClass.simpleName}")
            }
        }
    }

    internal fun dispatch(req: WebRequest): WebResponse {
        val allowedHosts = allowedHostsProvider()
        // 1. DNS Rebinding defense on every request
        if (!HostValidator.isAllowedHost(req.header("host"), allowedHosts)) {
            MipoLog.w("WebAdmin blocked Host header='${req.header("host")}' from ${req.remoteIp}")
            return WebResponse.error(403, "FORBIDDEN_HOST", "Invalid Host header.")
        }

        val isMutation = req.method in setOf("POST", "PUT", "DELETE")
        if (isMutation) {
            if (!CsrfValidator.isAllowedMutation(req.header(CsrfValidator.HEADER_NAME), req.header("origin"), allowedHosts)) {
                MipoLog.w("WebAdmin blocked CSRF on ${req.method} ${req.path} from ${req.remoteIp}")
                return WebResponse.error(403, "CSRF_BLOCKED", "Missing X-OpenMipo-Request header or invalid Origin.")
            }
        }

        // Static UI routes (unauthenticated login shell)
        if (req.method == "GET" && (req.path == "/" || req.path == "/index.html")) {
            val asset = handler.getStaticAsset("index.html")
            return if (asset != null) {
                WebResponse.bytes(200, asset.first, asset.second)
            } else {
                WebResponse.html(200, "<h1>Mipo Home Web Admin</h1>")
            }
        }
        if (req.method == "GET" && !req.path.startsWith("/api/")) {
            val rel = req.path.trimStart('/')
            if (rel.contains("..")) return WebResponse.error(400, "BAD_PATH", "Invalid path.")
            val asset = handler.getStaticAsset(rel)
            if (asset != null) return WebResponse.bytes(200, asset.first, asset.second)
            return WebResponse.error(404, "NOT_FOUND", "Asset not found.")
        }

        // Auth endpoints
        if (req.method == "POST" && req.path == "/api/login") {
            return handleLogin(req)
        }
        if (req.method == "POST" && req.path == "/api/login/qr") {
            return handleQrLogin(req)
        }
        if (req.method == "POST" && req.path == "/api/logout") {
            sessionManager.invalidateCookieHeader(req.header("cookie"))
            return WebResponse.json(
                200,
                """{"ok":true,"message":"Logged out"}""",
                mapOf("Set-Cookie" to sessionManager.buildClearCookieHeader()),
            )
        }

        // Every remaining /api/* route requires an authenticated session cookie
        if (!sessionManager.validateCookieHeader(req.header("cookie"))) {
            return WebResponse.error(401, "UNAUTHORIZED", "PIN login required.")
        }

        return when {
            req.method == "GET" && req.path == "/api/status" ->
                WebResponse.json(200, handler.getStatusJson())

            req.method == "GET" && req.path == "/api/snapshot.jpg" -> {
                val overlay = req.query["overlay"]?.equals("false", ignoreCase = true) != true
                val sourceId = req.query["source"]?.trim()?.takeIf { it.isNotEmpty() }
                val jpg = handler.getSnapshotJpeg(overlay, sourceId)
                if (jpg != null && jpg.isNotEmpty()) {
                    WebResponse.bytes(200, "image/jpeg", jpg, mapOf("Cache-Control" to "no-store"))
                } else {
                    WebResponse.error(404, "NO_SNAPSHOT", "No live camera frame available yet.")
                }
            }

            req.method == "GET" && req.path == "/api/config" ->
                WebResponse.json(200, handler.getConfigJson(), mapOf("Cache-Control" to "no-store"))

            req.method == "PUT" && req.path == "/api/config" -> {
                val (ok, msg) = handler.updateConfig(req.body)
                WebResponse.action(ok, msg, if (ok) 200 else 400)
            }

            req.method == "GET" && req.path == "/api/rules" ->
                WebResponse.bytes(
                    200,
                    "text/yaml; charset=utf-8",
                    handler.getRulesYaml().toByteArray(StandardCharsets.UTF_8),
                    mapOf("Cache-Control" to "no-store"),
                )

            req.method == "PUT" && req.path == "/api/rules" -> {
                val (ok, msg) = handler.updateRules(req.body)
                WebResponse.action(ok, msg, if (ok) 200 else 400)
            }

            req.method == "POST" && req.path == "/api/rules/reset" -> {
                val (ok, msg) = handler.resetRules()
                WebResponse.action(ok, msg, if (ok) 200 else 400)
            }

            // The Cloud AI prompt is server-managed and never editable from the LAN Web Admin.
            // No /api/prompt GET/PUT/reset route is exposed (the prompt stays bundled config only).

            req.method == "POST" && req.path == "/api/control/pause" -> {
                val (ok, msg) = handler.controlPause()
                WebResponse.action(ok, msg, if (ok) 200 else 400)
            }

            req.method == "POST" && req.path == "/api/control/resume" -> {
                val (ok, msg) = handler.controlResume()
                WebResponse.action(ok, msg, if (ok) 200 else 400)
            }

            req.method == "POST" && req.path == "/api/control/restart" -> {
                val (ok, msg) = handler.controlRestart()
                WebResponse.action(ok, msg, if (ok) 200 else 400)
            }

            req.method == "GET" && req.path == "/api/events" ->
                WebResponse.json(200, handler.getEventsJson(), mapOf("Cache-Control" to "no-store"))

            req.method == "DELETE" && req.path == "/api/events" -> {
                val (ok, msg) = handler.clearAllEvents()
                WebResponse.action(ok, msg, if (ok) 200 else 400)
            }

            req.method == "DELETE" && req.path.startsWith("/api/events/") && !req.path.removePrefix("/api/events/").contains("/") -> {
                val eventId = req.path.removePrefix("/api/events/").trim('/')
                val (ok, msg) = handler.deleteEvent(eventId)
                WebResponse.action(ok, msg, if (ok) 200 else 404)
            }

            req.method == "GET" && req.path == "/api/false-positives" ->
                WebResponse.json(200, handler.getFalsePositivesJson(), mapOf("Cache-Control" to "no-store"))

            req.method == "GET" && req.path.startsWith("/api/false-positives/") -> {
                val name = req.path.removePrefix("/api/false-positives/").trim('/')
                val jpg = handler.getFalsePositiveJpeg(name)
                if (jpg != null && jpg.isNotEmpty()) {
                    WebResponse.bytes(200, "image/jpeg", jpg, mapOf("Cache-Control" to "private, max-age=300"))
                } else {
                    WebResponse.error(404, "NOT_FOUND", "False-positive sample not found.")
                }
            }

            req.method == "DELETE" && req.path == "/api/false-positives" -> {
                val (ok, msg) = handler.clearFalsePositives()
                WebResponse.action(ok, msg, if (ok) 200 else 400)
            }

            req.method == "DELETE" && req.path.startsWith("/api/false-positives/") -> {
                val name = req.path.removePrefix("/api/false-positives/").trim('/')
                val (ok, msg) = handler.deleteFalsePositive(name)
                WebResponse.action(ok, msg, if (ok) 200 else 404)
            }

            req.method == "GET" && req.path == "/api/export/activity.json" ->
                WebResponse.json(
                    200,
                    handler.exportActivityJson(),
                    mapOf("Content-Disposition" to "attachment; filename=\"mipo_activity_export.json\""),
                )

            req.method == "GET" && req.path.startsWith("/api/events/") && req.path.endsWith("/collage.jpg") -> {
                val eventId = req.path.removePrefix("/api/events/").removeSuffix("/collage.jpg").trim('/')
                val jpg = handler.getEventCollageJpeg(eventId)
                if (jpg != null && jpg.isNotEmpty()) {
                    WebResponse.bytes(200, "image/jpeg", jpg, mapOf("Cache-Control" to "private, max-age=300"))
                } else {
                    WebResponse.error(404, "NOT_FOUND", "Collage not found.")
                }
            }

            req.method == "GET" && req.path.startsWith("/api/events/") && req.path.endsWith("/sequence") -> {
                val eventId = req.path.removePrefix("/api/events/").removeSuffix("/sequence").trim('/')
                val json = handler.getEventSequenceJson(eventId)
                if (json != null) {
                    WebResponse.json(200, json, mapOf("Cache-Control" to "no-store"))
                } else {
                    WebResponse.error(404, "NOT_FOUND", "No action sequence recorded for this event.")
                }
            }

            req.method == "GET" && req.path.startsWith("/api/events/") && req.path.contains("/sequence/") -> {
                val tail = req.path.removePrefix("/api/events/")
                val parts = tail.split("/sequence/")
                val eventId = parts.getOrNull(0)?.trim('/').orEmpty()
                val filename = parts.getOrNull(1)?.trim('/').orEmpty()
                val jpg = handler.getEventSequenceFrameJpeg(eventId, filename)
                if (jpg != null && jpg.isNotEmpty()) {
                    WebResponse.bytes(200, "image/jpeg", jpg, mapOf("Cache-Control" to "private, max-age=300"))
                } else {
                    WebResponse.error(404, "NOT_FOUND", "Sequence frame not found.")
                }
            }

            req.method == "POST" && req.path.startsWith("/api/events/") && req.path.endsWith("/false-positive") -> {
                val eventId = req.path.removePrefix("/api/events/").removeSuffix("/false-positive").trim('/')
                val (ok, msg) = handler.saveFalsePositive(eventId)
                WebResponse.action(ok, msg, if (ok) 200 else 404)
            }

            req.method == "POST" && req.path.startsWith("/api/events/") && req.path.endsWith("/star") -> {
                val eventId = req.path.removePrefix("/api/events/").removeSuffix("/star").trim('/')
                val starred = Regex("\"starred\"\\s*:\\s*(true|false)").find(req.body)
                    ?.groupValues?.get(1)?.equals("true", ignoreCase = true) ?: false
                val (ok, msg) = handler.setEventStarred(eventId, starred)
                WebResponse.action(ok, msg, if (ok) 200 else 404)
            }

            req.method == "POST" && req.path == "/api/test/ai" -> {
                val (ok, msg) = handler.testAi()
                WebResponse.action(ok, msg, 200)
            }

            req.method == "POST" && req.path == "/api/test/pushover" -> {
                val (ok, msg) = handler.testPushover()
                WebResponse.action(ok, msg, 200)
            }

            req.method == "POST" && req.path == "/api/test/heartbeat" -> {
                val (ok, msg) = handler.testHeartbeat()
                WebResponse.action(ok, msg, 200)
            }

            req.method == "POST" && req.path == "/api/test/digest" -> {
                val (ok, msg) = handler.testDigest()
                WebResponse.action(ok, msg, 200)
            }

            req.method == "GET" && req.path == "/api/cloud/plans" ->
                WebResponse.json(200, handler.getCloudPlansJson(), mapOf("Cache-Control" to "no-store"))

            req.method == "POST" && req.path == "/api/cloud/register" -> {
                val (ok, msg) = handler.cloudRegister(req.body)
                WebResponse.action(ok, msg, if (ok) 200 else 400)
            }

            req.method == "POST" && req.path == "/api/cloud/refresh" -> {
                val (ok, msg) = handler.cloudRefresh()
                WebResponse.action(ok, msg, 200)
            }

            req.method == "POST" && req.path == "/api/cloud/checkout" -> {
                val (ok, msg, url) = handler.cloudCheckout()
                val safeMsg = msg.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ")
                val urlJson = if (!url.isNullOrBlank()) {
                    "\"${url.replace("\\", "\\\\").replace("\"", "\\\"")}\""
                } else {
                    "null"
                }
                WebResponse.json(if (ok) 200 else 400, """{"ok":$ok,"message":"$safeMsg","checkout_url":$urlJson}""")
            }

            else -> WebResponse.error(404, "NOT_FOUND", "Route not found: ${req.method} ${req.path}")
        }
    }

    private fun handleLogin(req: WebRequest): WebResponse {
        val gate = pinRateLimiter.checkAllowed(req.remoteIp)
        if (gate is PinAttemptResult.LockedOut) {
            return WebResponse.error(
                429,
                "LOCKED_OUT",
                "Too many failed attempts. Retry in ${gate.retryAfterSeconds}s.",
                mapOf("Retry-After" to gate.retryAfterSeconds.toString()),
            )
        }
        val pin = Regex("\"pin\"\\s*:\\s*\"([^\"]*)\"").find(req.body)?.groupValues?.get(1).orEmpty()
        if (!handler.verifyPin(pin)) {
            val res = pinRateLimiter.recordFailure(req.remoteIp)
            return if (res is PinAttemptResult.LockedOut) {
                WebResponse.error(
                    429,
                    "LOCKED_OUT",
                    "Too many failed attempts. Locked for ${res.retryAfterSeconds}s.",
                    mapOf("Retry-After" to res.retryAfterSeconds.toString()),
                )
            } else {
                WebResponse.error(401, "INVALID_PIN", "Incorrect 6-digit Web Admin PIN.")
            }
        }
        pinRateLimiter.recordSuccess(req.remoteIp)
        val token = sessionManager.createSession()
        MipoLog.i("WebAdmin login succeeded from ${req.remoteIp}")
        return WebResponse.json(
            200,
            """{"ok":true,"message":"Authenticated"}""",
            mapOf("Set-Cookie" to sessionManager.buildSetCookieHeader(token)),
        )
    }

    private fun handleQrLogin(req: WebRequest): WebResponse {
        val gate = pinRateLimiter.checkAllowed(req.remoteIp)
        if (gate is PinAttemptResult.LockedOut) {
            return WebResponse.error(
                429,
                "LOCKED_OUT",
                "Too many failed attempts. Retry in ${gate.retryAfterSeconds}s.",
                mapOf("Retry-After" to gate.retryAfterSeconds.toString()),
            )
        }
        val qrToken = Regex("\"qr_token\"\\s*:\\s*\"([^\"]*)\"").find(req.body)?.groupValues?.get(1).orEmpty()
        if (!handler.verifyQrToken(qrToken)) {
            val res = pinRateLimiter.recordFailure(req.remoteIp)
            return if (res is PinAttemptResult.LockedOut) {
                WebResponse.error(
                    429,
                    "LOCKED_OUT",
                    "Too many failed attempts. Locked for ${res.retryAfterSeconds}s.",
                    mapOf("Retry-After" to res.retryAfterSeconds.toString()),
                )
            } else {
                WebResponse.error(401, "INVALID_QR_TOKEN", "QR code expired or invalid. Scan a fresh QR or enter the 6-digit code.")
            }
        }
        pinRateLimiter.recordSuccess(req.remoteIp)
        val sessionToken = sessionManager.createSession()
        MipoLog.i("WebAdmin QR auto-login succeeded from ${req.remoteIp}")
        return WebResponse.json(
            200,
            """{"ok":true,"message":"Authenticated via QR"}""",
            mapOf("Set-Cookie" to sessionManager.buildSetCookieHeader(sessionToken)),
        )
    }

    private fun parseRequest(input: BufferedInputStream, remoteIp: String): WebRequest? {
        val headerBuf = ByteArrayOutputStream()
        var state = 0
        while (headerBuf.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) return null
            headerBuf.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (state == 4) break
        }
        val headerStr = headerBuf.toString(StandardCharsets.ISO_8859_1.name())
        val lines = headerStr.split("\r\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null

        val parts = lines[0].split(' ')
        if (parts.size < 2) return null
        val method = parts[0].uppercase(Locale.US)
        val rawTarget = parts[1]
        val pathPart = rawTarget.substringBefore('?')
        val queryPart = rawTarget.substringAfter('?', "")
        val query = parseQuery(queryPart)

        val headers = mutableMapOf<String, String>()
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase(Locale.US)] = line.substring(idx + 1).trim()
            }
        }

        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
        val bodyBytes = if (contentLength > 0) {
            val buf = ByteArray(contentLength)
            var offset = 0
            while (offset < contentLength) {
                val read = input.read(buf, offset, contentLength - offset)
                if (read <= 0) break
                offset += read
            }
            buf.copyOf(offset)
        } else {
            ByteArray(0)
        }

        return WebRequest(
            method = method,
            path = pathPart,
            query = query,
            headers = headers,
            body = bodyBytes.toString(StandardCharsets.UTF_8),
            remoteIp = remoteIp,
        )
    }

    private fun parseQuery(queryStr: String): Map<String, String> {
        if (queryStr.isBlank()) return emptyMap()
        return queryStr.split('&').mapNotNull { pair ->
            val k = pair.substringBefore('=')
            val v = pair.substringAfter('=', "")
            if (k.isBlank()) null else {
                URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
            }
        }.toMap()
    }

    private fun writeResponse(output: OutputStream, resp: WebResponse) {
        val reason = when (resp.status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            else -> "OK"
        }
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(resp.status).append(' ').append(reason).append("\r\n")
        sb.append("Content-Type: ").append(resp.contentType).append("\r\n")
        sb.append("Content-Length: ").append(resp.body.size).append("\r\n")
        sb.append("X-Content-Type-Options: nosniff\r\n")
        sb.append("X-Frame-Options: DENY\r\n")
        sb.append("Connection: close\r\n")
        for ((k, v) in resp.extraHeaders) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(StandardCharsets.ISO_8859_1))
        output.write(resp.body)
        output.flush()
    }

    companion object {
        const val DEFAULT_PORT = 8080
        private const val MAX_HEADER_BYTES = 32 * 1024
        private const val MAX_BODY_BYTES = 512 * 1024
    }
}
