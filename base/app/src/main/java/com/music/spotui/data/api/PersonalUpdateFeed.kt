package com.music.spotui.data.api

import app.myspoti.engine.BuildConfig
import okhttp3.OkHttpClient
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Trusts the owner's feed certificate only for this client's HTTPS requests. */
internal object PersonalUpdateFeed {
    fun client(builder: OkHttpClient.Builder): OkHttpClient {
        val bytes = Base64.getDecoder().decode(BuildConfig.PERSONAL_UPDATE_CERTIFICATE)
        val certificate = CertificateFactory.getInstance("X.509").generateCertificate(bytes.inputStream())
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("update-feed", certificate)
        }
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        val trust = factory.trustManagers.filterIsInstance<X509TrustManager>().single()
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        return builder.sslSocketFactory(tls.socketFactory, trust).followRedirects(false).build()
    }
}
