package com.openmipo.hub.vision

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.openmipo.hub.core.DiscoveredDeviceKind
import com.openmipo.hub.core.DiscoveredLanDevice
import com.openmipo.hub.core.OnvifDiscoveryParser
import com.openmipo.hub.util.MipoLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 3-in-1 Zero-Root Local Wi-Fi Auto-Discovery Engine:
 * 1. ONVIF WS-Discovery (UDP 239.255.255.250:3702) for Tapo / Reolink / standard IP cams
 * 2. Android NsdManager mDNS (_rtsp._tcp & _esphomelib._tcp) for cameras & future ESPHome radars
 * 3. Fast concurrent TCP 554 subnet probe for non-ONVIF RTSP cameras (e.g. Wyze official RTSP)
 */
class LanCameraDiscovery(
    private val context: Context,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build(),
) {
    suspend fun discoverAll(timeoutMs: Long = 3_800L): List<DiscoveredLanDevice> = withContext(Dispatchers.IO) {
        val found = ConcurrentHashMap<String, DiscoveredLanDevice>()
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wifi?.createMulticastLock("MipoLanDiscovery")?.apply {
            setReferenceCounted(false)
            acquire()
        }
        try {
            coroutineScope {
                val onvifJob = async { scanOnvifMulticast(found, timeoutMs) }
                val mdnsJob = async { scanMdns(found, timeoutMs) }
                val rtspPortJob = async { scanSubnetRtspPort554(found) }
                awaitAll(onvifJob, mdnsJob, rtspPortJob)
            }
        } catch (e: Exception) {
            MipoLog.w("LAN discovery error: ${e.javaClass.simpleName}")
        } finally {
            try {
                if (lock?.isHeld == true) lock.release()
            } catch (_: Exception) {
                // Ignore
            }
        }
        found.values.sortedWith(compareBy<DiscoveredLanDevice> { it.kind.ordinal }.thenBy { it.ip })
    }

    /**
     * Resolves an authenticated sub-stream RTSP URL for a discovered camera.
     * Prefers ONVIF GetProfiles -> GetStreamUri; falls back to brand sub-stream path templates.
     */
    suspend fun resolveRtspUrl(
        device: DiscoveredLanDevice,
        username: String,
        password: String,
    ): String = withContext(Dispatchers.IO) {
        if (device.onvifServiceUrl.isNotBlank() && username.isNotBlank()) {
            val fromOnvif = queryOnvifStreamUri(device.onvifServiceUrl, username, password)
            if (!fromOnvif.isNullOrBlank()) {
                return@withContext OnvifDiscoveryParser.injectCredentials(fromOnvif, username, password)
            }
        }
        val path = OnvifDiscoveryParser.defaultPathsForBrand(device.brand).first()
        val raw = "rtsp://${device.ip}:${device.port}$path"
        OnvifDiscoveryParser.injectCredentials(raw, username, password)
    }

    private fun scanOnvifMulticast(
        found: ConcurrentHashMap<String, DiscoveredLanDevice>,
        timeoutMs: Long,
    ) {
        var socket: MulticastSocket? = null
        try {
            socket = MulticastSocket(0).apply {
                soTimeout = 700
                reuseAddress = true
            }
            val group = InetAddress.getByName("239.255.255.250")
            val probe = OnvifDiscoveryParser.buildWsDiscoveryProbeXml(UUID.randomUUID().toString())
                .toByteArray(Charsets.UTF_8)
            socket.send(DatagramPacket(probe, probe.size, group, 3702))

            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = ByteArray(8192)
            while (System.currentTimeMillis() < deadline) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    socket.receive(pkt)
                    val xml = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                    val senderIp = pkt.address?.hostAddress.orEmpty()
                    val parsed = OnvifDiscoveryParser.parseProbeMatchXml(xml, senderIp)
                    if (parsed != null) {
                        found[parsed.ip] = parsed
                    }
                } catch (_: SocketTimeoutException) {
                    // Continue until deadline
                }
            }
        } catch (e: Exception) {
            MipoLog.d("ONVIF scan note: ${e.javaClass.simpleName}")
        } finally {
            try {
                socket?.close()
            } catch (_: Exception) {
                // Ignore
            }
        }
    }

    private suspend fun scanMdns(
        found: ConcurrentHashMap<String, DiscoveredLanDevice>,
        timeoutMs: Long,
    ) {
        val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val listeners = mutableListOf<NsdManager.DiscoveryListener>()
        val serviceTypes = listOf(
            "_rtsp._tcp." to DiscoveredDeviceKind.RTSP_CAMERA,
            "_esphomelib._tcp." to DiscoveredDeviceKind.ESPHOME_SENSOR,
        )
        try {
            for ((svcType, kind) in serviceTypes) {
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(regType: String) = Unit
                    override fun onServiceFound(service: NsdServiceInfo) {
                        @Suppress("DEPRECATION")
                        try {
                            nsd.resolveService(
                                service,
                                object : NsdManager.ResolveListener {
                                    override fun onResolveFailed(info: NsdServiceInfo, err: Int) = Unit
                                    override fun onServiceResolved(info: NsdServiceInfo) {
                                        @Suppress("DEPRECATION")
                                        val ip = info.host?.hostAddress ?: return
                                        val name = info.serviceName.ifBlank { "Home Device" }
                                        val brand = OnvifDiscoveryParser.inferBrand(name)
                                        found.putIfAbsent(
                                            ip,
                                            DiscoveredLanDevice(
                                                ip = ip,
                                                port = info.port.takeIf { it > 0 } ?: 554,
                                                hardwareUuid = "mdns-$name",
                                                displayName = name.take(36),
                                                brand = brand,
                                                kind = kind,
                                            ),
                                        )
                                    }
                                },
                            )
                        } catch (_: Exception) {
                            // Ignore transient NSD resolve collisions
                        }
                    }

                    override fun onServiceLost(service: NsdServiceInfo) = Unit
                    override fun onDiscoveryStopped(serviceType: String) = Unit
                    override fun onStartDiscoveryFailed(serviceType: String, err: Int) = Unit
                    override fun onStopDiscoveryFailed(serviceType: String, err: Int) = Unit
                }
                listeners += listener
                try {
                    nsd.discoverServices(svcType, NsdManager.PROTOCOL_DNS_SD, listener)
                } catch (_: Exception) {
                    // Ignore
                }
            }
            delay(timeoutMs.coerceAtMost(3_200L))
        } finally {
            for (l in listeners) {
                try {
                    nsd.stopServiceDiscovery(l)
                } catch (_: Exception) {
                    // Ignore
                }
            }
        }
    }

    private suspend fun scanSubnetRtspPort554(found: ConcurrentHashMap<String, DiscoveredLanDevice>) {
        val localIp = findLocalIpv4() ?: return
        val prefix = localIp.substringBeforeLast('.')
        val selfLastOctet = localIp.substringAfterLast('.').toIntOrNull() ?: -1
        val sem = Semaphore(32)
        coroutineScope {
            (1..254).filter { it != selfLastOctet }.map { octet ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val candidateIp = "$prefix.$octet"
                        if (found.containsKey(candidateIp)) return@withPermit
                        var sock: Socket? = null
                        try {
                            sock = Socket()
                            sock.connect(InetSocketAddress(candidateIp, 554), 180)
                            found.putIfAbsent(
                                candidateIp,
                                DiscoveredLanDevice(
                                    ip = candidateIp,
                                    port = 554,
                                    hardwareUuid = "rtsp-$candidateIp",
                                    displayName = "Wi-Fi Camera ($candidateIp)",
                                    brand = "Home",
                                    kind = DiscoveredDeviceKind.RTSP_CAMERA,
                                ),
                            )
                        } catch (_: Exception) {
                            // Port closed or host unreachable
                        } finally {
                            try {
                                sock?.close()
                            } catch (_: Exception) {
                                // Ignore
                            }
                        }
                    }
                }
            }.awaitAll()
        }
    }

    private fun queryOnvifStreamUri(serviceUrl: String, username: String, password: String): String? {
        return try {
            val mediaUrl = serviceUrl.replace("/device_service", "/media_service")
            val targets = listOf(mediaUrl, serviceUrl).distinct()
            for (target in targets) {
                val profilesXml = postSoap(target, OnvifDiscoveryParser.buildGetProfilesSoap(makeSecHeader(username, password)))
                val token = profilesXml?.let { OnvifDiscoveryParser.selectPreferredProfileToken(it) } ?: continue
                val uriXml = postSoap(
                    target,
                    OnvifDiscoveryParser.buildGetStreamUriSoap(token, makeSecHeader(username, password)),
                )
                val uri = uriXml?.let { OnvifDiscoveryParser.parseStreamUri(it) }
                if (!uri.isNullOrBlank()) return uri
            }
            null
        } catch (e: Exception) {
            MipoLog.d("ONVIF GetStreamUri fallback: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun makeSecHeader(username: String, password: String): String {
        val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return OnvifDiscoveryParser.buildWsSecurityHeader(username, password, nonce, fmt.format(Date()))
    }

    private fun postSoap(url: String, soapXml: String): String? {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Content-Type", "application/soap+xml; charset=utf-8")
                .post(soapXml.toRequestBody(SOAP_MEDIA))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun findLocalIpv4(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address && addr.isSiteLocalAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private val SOAP_MEDIA = "application/soap+xml; charset=utf-8".toMediaType()
    }
}
