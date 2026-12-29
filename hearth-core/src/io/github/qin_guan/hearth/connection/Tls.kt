package io.github.qin_guan.hearth.connection

import io.github.qin_guan.hearth.HearthConfig
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.cio.CIOEngineConfig
import org.slf4j.LoggerFactory
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

/** Applies [HearthConfig.insecureTls] to a client. */
internal fun HttpClientConfig<CIOEngineConfig>.applyTls(config: HearthConfig) {
    if (!config.insecureTls) return
    LoggerFactory.getLogger("io.github.qin_guan.hearth.connection.Tls").warn(
        "insecureTls is enabled: the certificate of {} is NOT verified, " +
            "so the access token can be intercepted",
        config.url,
    )
    engine { https { trustManager = TrustAllCertificates } }
}

private object TrustAllCertificates : X509TrustManager {
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String): Unit = Unit
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String): Unit = Unit
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
