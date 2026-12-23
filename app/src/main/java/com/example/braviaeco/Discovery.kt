package com.example.braviaeco

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/** Recherche automatique de la TV et du décodeur sur le réseau local. */
object Discovery {

    /** Adresse IP de la TV Sony (réponse SSDP au service IRCC). À appeler hors du thread principal. */
    fun findTv(): Result<String> = runCatching {
        val query = ("M-SEARCH * HTTP/1.1\r\n" +
            "HOST: 239.255.255.250:1900\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: 2\r\n" +
            "ST: urn:schemas-sony-com:service:IRCC:1\r\n\r\n").toByteArray(Charsets.US_ASCII)
        val socket = DatagramSocket()
        try {
            socket.soTimeout = 3500
            val group = InetAddress.getByName("239.255.255.250")
            socket.send(DatagramPacket(query, query.size, group, 1900))
            socket.send(DatagramPacket(query, query.size, group, 1900))
            val buf = ByteArray(2048)
            val packet = DatagramPacket(buf, buf.size)
            socket.receive(packet)
            packet.address?.hostAddress ?: error("Réponse sans adresse")
        } catch (e: SocketTimeoutException) {
            error("Aucune TV Sony trouvée (TV allumée ? même Wi-Fi ?)")
        } finally {
            socket.close()
        }
    }

    /**
     * Adresse IP du décodeur Android TV (annonce mDNS de sa télécommande réseau).
     * [onResult] est appelé une fois sur le thread principal, avec null si rien n'est trouvé.
     */
    fun findDecoder(ctx: Context, excludeIp: String, alsoExclude: Set<String> = emptySet(), onResult: (String?) -> Unit) {
        val ui = Handler(Looper.getMainLooper())
        val nsd = ctx.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        if (nsd == null) {
            ui.post { onResult(null) }
            return
        }
        var done = false
        var listener: NsdManager.DiscoveryListener? = null

        fun finish(ip: String?) {
            ui.post {
                if (!done) {
                    done = true
                    val l = listener
                    if (l != null) runCatching { nsd.stopServiceDiscovery(l) }
                    onResult(ip)
                }
            }
        }

        val created = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String?) {}
            override fun onDiscoveryStopped(serviceType: String?) {}
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo?) {}

            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                finish(null)
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                if (serviceInfo == null) return
                // Chromecast pas encore configuré dans l'appli : reconnu à son nom.
                if (serviceInfo.serviceName.orEmpty().contains("chromecast", ignoreCase = true)) return
                runCatching {
                    nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {}

                        override fun onServiceResolved(info: NsdServiceInfo?) {
                            val ip = info?.host?.hostAddress
                            if (ip != null && ip != excludeIp && ip !in alsoExclude && !ip.contains(':')) finish(ip)
                        }
                    })
                }
            }
        }
        listener = created
        val started = runCatching {
            nsd.discoverServices("_androidtvremote2._tcp", NsdManager.PROTOCOL_DNS_SD, created)
        }
        if (started.isFailure) {
            finish(null)
            return
        }
        ui.postDelayed({ finish(null) }, 7000)
    }

    /**
     * Tous les appareils Android TV annoncés (nom mDNS → IP), après [timeoutMs].
     * [onResult] est appelé une fois sur le thread principal (liste vide si rien).
     */
    fun findAllAtv(ctx: Context, timeoutMs: Long = 6000, onResult: (List<Pair<String, String>>) -> Unit) {
        val ui = Handler(Looper.getMainLooper())
        val nsd = ctx.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        if (nsd == null) {
            ui.post { onResult(emptyList()) }
            return
        }
        val found = java.util.Collections.synchronizedList(ArrayList<Pair<String, String>>())
        // Une seule résolution à la fois : certaines versions d'Android refusent les résolutions simultanées.
        val queue = java.util.concurrent.LinkedBlockingQueue<NsdServiceInfo>()
        var resolving = false
        var done = false

        fun next() {
            if (done || resolving) return
            val info = queue.poll() ?: return
            resolving = true
            val started = runCatching {
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo?, errorCode: Int) {
                        ui.post { resolving = false; next() }
                    }

                    override fun onServiceResolved(i: NsdServiceInfo?) {
                        val ip = i?.host?.hostAddress
                        val name = i?.serviceName ?: ""
                        if (ip != null && !ip.contains(':') && found.none { it.second == ip }) found.add(name to ip)
                        ui.post { resolving = false; next() }
                    }
                })
            }
            if (started.isFailure) resolving = false
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String?) {}
            override fun onDiscoveryStopped(serviceType: String?) {}
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo?) {}
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                if (serviceInfo == null) return
                queue.add(serviceInfo)
                ui.post { next() }
            }
        }
        val started = runCatching {
            nsd.discoverServices("_androidtvremote2._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
        }
        ui.postDelayed({
            done = true
            if (started.isSuccess) runCatching { nsd.stopServiceDiscovery(listener) }
            onResult(found.toList())
        }, if (started.isSuccess) timeoutMs else 0L)
    }
}
