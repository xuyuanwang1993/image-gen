package com.imagegen.frpclient

import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

/** 在手机上直接判断「DNS → TCP → TLS」三关，定位连不上是哪一层的问题 */
object ConnectionTester {

    data class Result(val ok: Boolean, val detail: String)

    fun test(host: String, port: Int, caFile: File?, timeoutMs: Int = 8000): Result {
        if (host.isBlank()) return Result(false, "服务器地址为空")
        if (port !in 1..65535) return Result(false, "端口非法：$port")

        // 1) DNS
        val addresses = runCatching { InetAddress.getAllByName(host) }
            .getOrElse { return Result(false, "DNS 解析失败：${it.message ?: host}") }
        val addrLine = addresses.joinToString(", ") { it.hostAddress ?: "?" }

        // 2) TCP
        runCatching {
            Socket().use { it.connect(InetSocketAddress(addresses.first(), port), timeoutMs) }
        }.onFailure {
            return Result(false, "DNS 正常（$addrLine），但 TCP 连不上 $host:$port：${it.message}")
        }

        // 3) TLS（CA 存在才测）
        if (caFile == null || !caFile.isFile) {
            return Result(true, "TCP 可达（$addrLine）。未导入 CA，跳过 TLS 校验")
        }
        return runCatching {
            val cf = CertificateFactory.getInstance("X.509")
            val ca = caFile.inputStream().use { cf.generateCertificate(it) }
            val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null)
                setCertificateEntry("frp-ca", ca)
            }
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(ks)
            }
            val ctx = SSLContext.getInstance("TLS").apply {
                init(null, tmf.trustManagers, null)
            }
            val socket = ctx.socketFactory.createSocket() as SSLSocket
            socket.use {
                it.connect(InetSocketAddress(host, port), timeoutMs)
                it.soTimeout = timeoutMs
                it.startHandshake()
                val cert = it.session.peerCertificates.firstOrNull()
                Result(true, "TCP + TLS 都通过（$addrLine）\n服务端证书：${cert?.let { c -> c.type } ?: "未知"}")
            }
        }.getOrElse {
            Result(false, "TCP 通，但 TLS 握手失败：${it.message ?: it.javaClass.simpleName}")
        }
    }
}
