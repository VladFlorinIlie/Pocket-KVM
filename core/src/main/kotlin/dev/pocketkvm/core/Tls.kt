package dev.pocketkvm.core

import okhttp3.OkHttpClient
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** The server's certificate is neither issued by a known authority nor the one the user accepted. */
class UntrustedCertificateException(
    val fingerprint: String,
    val subject: String,
    /** True when a different certificate had been accepted before, which is what an attack looks like. */
    val changed: Boolean,
) : CertificateException("Untrusted certificate $fingerprint")

fun X509Certificate.sha256(): String =
    MessageDigest.getInstance("SHA-256").digest(encoded).joinToString(":") { "%02X".format(it) }

/**
 * PiKVM ships with a self-signed certificate. Rather than turning checks off, the user accepts one
 * certificate once and only that exact certificate is trusted from then on.
 */
class PinningTrustManager(private val pin: String?, private val system: X509TrustManager = systemTrust()) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
        val leaf = chain.firstOrNull() ?: throw CertificateException("Empty certificate chain")
        val print = leaf.sha256()
        if (print == pin) return
        try {
            system.checkServerTrusted(chain, authType)
        } catch (e: CertificateException) {
            throw UntrustedCertificateException(print, leaf.subjectX500Principal.name, changed = pin != null)
        }
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
        throw CertificateException("Not a server")

    override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers

    companion object {
        fun systemTrust(): X509TrustManager {
            val f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            f.init(null as KeyStore?)
            return f.trustManagers.filterIsInstance<X509TrustManager>().first()
        }
    }
}

fun OkHttpClient.Builder.pinnedTo(pin: String?): OkHttpClient.Builder {
    // OkHttp's own verifier, taken before it is replaced below
    val byName: HostnameVerifier = OkHttpClient().hostnameVerifier
    val trust = PinningTrustManager(pin)
    val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
    sslSocketFactory(ctx.socketFactory, trust)
    // A pinned certificate identifies the device by itself, whatever address it is reached at.
    hostnameVerifier { host, session ->
        val leaf = session.peerCertificates.firstOrNull() as? X509Certificate
        (pin != null && leaf?.sha256() == pin) || byName.verify(host, session)
    }
    return this
}
