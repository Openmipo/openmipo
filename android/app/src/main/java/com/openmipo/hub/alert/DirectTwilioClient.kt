package com.openmipo.hub.alert

import com.openmipo.hub.util.MipoLog
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

data class DirectVoiceCallResult(
    val ok: Boolean,
    val message: String,
    val httpStatus: Int = 0,
)

/**
 * Direct-from-phone Twilio Voice escalation client (Slot C).
 * Credentials stay encrypted on the user's phone and NEVER touch openmipo-saas servers.
 */
class DirectTwilioClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val apiBaseUrl: String = "https://api.twilio.com/2010-04-01",
) {
    fun placeVoiceCall(
        accountSid: String,
        authToken: String,
        fromNumber: String,
        toNumber: String,
        spokenMessage: String,
    ): DirectVoiceCallResult {
        val sid = accountSid.trim()
        val token = authToken.trim()
        val from = fromNumber.trim()
        val to = toNumber.trim()
        if (sid.isBlank() || token.isBlank() || from.isBlank() || to.isBlank()) {
            return DirectVoiceCallResult(ok = false, message = "Custom voice calling is not fully configured.")
        }
        val escaped = spokenMessage
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        val twiml = "<Response><Say voice=\"Polly.Joanna\">$escaped</Say><Pause length=\"2\"/>" +
            "<Say voice=\"Polly.Joanna\">$escaped</Say></Response>"
        val form = FormBody.Builder()
            .add("To", to)
            .add("From", from)
            .add("Twiml", twiml)
            .build()

        val url = "${apiBaseUrl.trimEnd('/')}/Accounts/$sid/Calls.json"
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", Credentials.basic(sid, token))
                .post(form)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    MipoLog.i("Direct custom voice call queued (${resp.code})")
                    DirectVoiceCallResult(ok = true, message = "Wake-up call started", httpStatus = resp.code)
                } else {
                    MipoLog.w("Direct custom voice call failed (${resp.code})")
                    DirectVoiceCallResult(
                        ok = false,
                        message = "Custom voice service could not place the call.",
                        httpStatus = resp.code,
                    )
                }
            }
        } catch (e: IOException) {
            MipoLog.w("Direct custom voice IO error: ${e.javaClass.simpleName}")
            DirectVoiceCallResult(ok = false, message = "Could not reach voice service.")
        } catch (e: Exception) {
            MipoLog.w("Direct custom voice error: ${e.javaClass.simpleName}")
            DirectVoiceCallResult(ok = false, message = "Voice call error: ${e.javaClass.simpleName}")
        }
    }

    companion object {
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
