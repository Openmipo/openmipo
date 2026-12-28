package com.openmipo.hub.server

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.openmipo.hub.util.MipoLog

/**
 * Advertises the embedded LAN Web Admin server via mDNS (`_http._tcp` / `MipoHome`).
 */
class MdnsAdvertiser(context: Context) {
    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private var listener: NsdManager.RegistrationListener? = null

    fun register(port: Int) {
        val manager = nsdManager ?: return
        if (listener != null) return

        val info = NsdServiceInfo().apply {
            serviceName = "MipoHome"
            serviceType = "_http._tcp."
            setPort(port)
        }
        val regListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                MipoLog.i("mDNS registered: ${serviceInfo.serviceName} (_http._tcp) on port $port")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                MipoLog.w("mDNS registration failed (code=$errorCode)")
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                MipoLog.d("mDNS unregistered: ${serviceInfo.serviceName}")
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        try {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, regListener)
            listener = regListener
        } catch (e: Exception) {
            MipoLog.w("mDNS advertise error: ${e.javaClass.simpleName}")
        }
    }

    fun unregister() {
        val manager = nsdManager ?: return
        val reg = listener ?: return
        listener = null
        try {
            manager.unregisterService(reg)
        } catch (_: Exception) {
        }
    }
}
