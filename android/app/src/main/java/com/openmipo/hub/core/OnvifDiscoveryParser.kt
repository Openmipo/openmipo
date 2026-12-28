package com.openmipo.hub.core

import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale

enum class DiscoveredDeviceKind {
    ONVIF_CAMERA,
    RTSP_CAMERA,
    ESPHOME_SENSOR,
}

data class DiscoveredLanDevice(
    val ip: String,
    val port: Int = 554,
    val onvifServiceUrl: String = "",
    val hardwareUuid: String = "",
    val displayName: String,
    val brand: String,
    val kind: DiscoveredDeviceKind,
)

/**
 * Pure-Kotlin ONVIF WS-Discovery, SOAP UsernameToken, and RTSP URI parser (zero android.* imports).
 */
object OnvifDiscoveryParser {

    fun buildWsDiscoveryProbeXml(messageUuid: String): String =
        """<?xml version="1.0" encoding="UTF-8"?>
<e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope"
            xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing"
            xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery"
            xmlns:dn="http://www.onvif.org/ver10/network/wsdl">
  <e:Header>
    <w:MessageID>uuid:$messageUuid</w:MessageID>
    <w:To e:mustUnderstand="true">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>
    <w:Action e:mustUnderstand="true">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action>
  </e:Header>
  <e:Body>
    <d:Probe>
      <d:Types>dn:NetworkVideoTransmitter</d:Types>
    </d:Probe>
  </e:Body>
</e:Envelope>"""

    fun parseProbeMatchXml(xml: String, senderIp: String): DiscoveredLanDevice? {
        if (!xml.contains("ProbeMatch", ignoreCase = true) && !xml.contains("XAddrs", ignoreCase = true)) {
            return null
        }
        val xaddrs = Regex("<[^>]*XAddrs[^>]*>([^<]+)</[^>]*XAddrs>", RegexOption.IGNORE_CASE)
            .find(xml)?.groupValues?.get(1)?.trim().orEmpty()
        val firstUrl = xaddrs.split(Regex("\\s+")).firstOrNull { it.startsWith("http") }.orEmpty()
        val uuid = Regex("<[^>]*Address[^>]*>([^<]+)</[^>]*Address>", RegexOption.IGNORE_CASE)
            .find(xml)?.groupValues?.get(1)?.trim().orEmpty()
        val scopes = Regex("<[^>]*Scopes[^>]*>([^<]+)</[^>]*Scopes>", RegexOption.IGNORE_CASE)
            .find(xml)?.groupValues?.get(1)?.trim().orEmpty()

        val brand = inferBrand("$scopes $firstUrl")
        val modelName = extractScopeValue(scopes, "name")
            ?: extractScopeValue(scopes, "hardware")
            ?: "$brand Camera"
        val ip = extractIpFromUrl(firstUrl) ?: senderIp
        if (ip.isBlank()) return null

        return DiscoveredLanDevice(
            ip = ip,
            port = 554,
            onvifServiceUrl = firstUrl,
            hardwareUuid = uuid.ifBlank { "onvif-$ip" },
            displayName = modelName.replace("%20", " ").trim().take(36),
            brand = brand,
            kind = DiscoveredDeviceKind.ONVIF_CAMERA,
        )
    }

    fun inferBrand(text: String): String {
        val lower = text.lowercase(Locale.US)
        return when {
            lower.contains("tapo") || lower.contains("tp-link") || lower.contains("tplink") -> "Tapo"
            lower.contains("reolink") -> "Reolink"
            lower.contains("wyze") -> "Wyze"
            lower.contains("eufy") || lower.contains("anker") -> "Eufy"
            lower.contains("amcrest") -> "Amcrest"
            lower.contains("hikvision") -> "Hikvision"
            lower.contains("dahua") -> "Dahua"
            else -> "Home"
        }
    }

    fun buildWsSecurityHeader(
        username: String,
        password: String,
        nonceBytes: ByteArray,
        createdIso: String,
    ): String {
        val sha1 = MessageDigest.getInstance("SHA-1")
        sha1.update(nonceBytes)
        sha1.update(createdIso.toByteArray(Charsets.UTF_8))
        sha1.update(password.toByteArray(Charsets.UTF_8))
        val digestB64 = Base64.getEncoder().encodeToString(sha1.digest())
        val nonceB64 = Base64.getEncoder().encodeToString(nonceBytes)
        return """<s:Header>
  <Security s:mustUnderstand="1" xmlns="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd">
    <UsernameToken>
      <Username>${escapeXml(username)}</Username>
      <Password Type="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest">$digestB64</Password>
      <Nonce EncodingType="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary">$nonceB64</Nonce>
      <Created xmlns="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd">$createdIso</Created>
    </UsernameToken>
  </Security>
</s:Header>"""
    }

    fun buildGetProfilesSoap(securityHeader: String): String =
        """<?xml version="1.0" encoding="UTF-8"?>
<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:trt="http://www.onvif.org/ver10/media/wsdl">
  $securityHeader
  <s:Body><trt:GetProfiles/></s:Body>
</s:Envelope>"""

    fun buildGetStreamUriSoap(profileToken: String, securityHeader: String): String =
        """<?xml version="1.0" encoding="UTF-8"?>
<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:trt="http://www.onvif.org/ver10/media/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">
  $securityHeader
  <s:Body>
    <trt:GetStreamUri>
      <trt:StreamSetup>
        <tt:Stream>RTP-Unicast</tt:Stream>
        <tt:Transport><tt:Protocol>RTSP</tt:Protocol></tt:Transport>
      </trt:StreamSetup>
      <trt:ProfileToken>${escapeXml(profileToken)}</trt:ProfileToken>
    </trt:GetStreamUri>
  </s:Body>
</s:Envelope>"""

    /**
     * Extracts ONVIF media profile tokens and prefers the sub-stream (lower CPU/Wi-Fi load)
     * whenever multiple profiles are advertised (e.g., profile_2 / subStream / stream2).
     */
    fun selectPreferredProfileToken(profilesXml: String): String? {
        val tokens = Regex("<[^>]*Profiles[^>]*token\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
            .findAll(profilesXml)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotBlank() }
            .toList()
        if (tokens.isEmpty()) return null
        val subMatch = tokens.firstOrNull { tok ->
            val l = tok.lowercase(Locale.US)
            l.contains("sub") || l.contains("stream2") || l.contains("profile_2") || l.contains("profile2") || l.contains("minor")
        }
        return subMatch ?: tokens.last()
    }

    fun parseStreamUri(streamUriXml: String): String? =
        Regex("<[^>]*Uri[^>]*>([^<]+)</[^>]*Uri>", RegexOption.IGNORE_CASE)
            .find(streamUriXml)
            ?.groupValues?.get(1)
            ?.trim()
            ?.replace("&amp;", "&")
            ?.takeIf { it.startsWith("rtsp://", ignoreCase = true) }

    fun injectCredentials(rtspUri: String, username: String, password: String): String {
        val cleanUser = username.trim()
        val cleanPass = password.trim()
        if (cleanUser.isBlank() || !rtspUri.startsWith("rtsp://", ignoreCase = true)) return rtspUri
        val withoutScheme = rtspUri.substring(7)
        if (withoutScheme.contains("@")) return rtspUri
        val encUser = URLEncoder.encode(cleanUser, "UTF-8").replace("+", "%20")
        val encPass = URLEncoder.encode(cleanPass, "UTF-8").replace("+", "%20")
        return "rtsp://$encUser:$encPass@$withoutScheme"
    }

    fun defaultPathsForBrand(brand: String): List<String> = when (brand.lowercase(Locale.US)) {
        "tapo" -> listOf("/stream2", "/stream1")
        "reolink" -> listOf("/h264Preview_01_sub", "/h264Preview_01_main")
        "wyze" -> listOf("/live")
        "eufy" -> listOf("/live0")
        else -> listOf("/stream2", "/h264Preview_01_sub", "/live", "/stream1")
    }

    private fun extractScopeValue(scopes: String, key: String): String? =
        Regex("onvif://www\\.onvif\\.org/$key/([^\\s]+)", RegexOption.IGNORE_CASE)
            .find(scopes)?.groupValues?.get(1)

    private fun extractIpFromUrl(url: String): String? =
        Regex("https?://([0-9]{1,3}(?:\\.[0-9]{1,3}){3})").find(url)?.groupValues?.get(1)

    private fun escapeXml(raw: String): String =
        raw.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
}
