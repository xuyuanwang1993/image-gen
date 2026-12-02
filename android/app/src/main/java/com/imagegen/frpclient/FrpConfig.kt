package com.imagegen.frpclient

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** TLS 证书：只存文件名，实际文件在 filesDir/ssl/ 下 */
data class SslConfig(
    var enableTls: Boolean = true,
    var certName: String = "local.crt",
    var keyName: String = "local.key",
    var caName: String = "ca_root.crt",
)

/** 一条访问规则 = 一个 accessor listener */
data class ListenerRule(
    var serviceName: String = "",
    var listenHost: String = "127.0.0.1",
    var listenPort: String = "",
    var serviceType: Int = 0, // 0=tcp 1=udp
    var enableP2p: Boolean = true,
)

/**
 * 客户端配置模型：本 App 只做 accessor，services 恒为空。
 * 字段和 fundamental/src/rpc/proxy/frp/frp_config_types.hpp 一一对应。
 */
data class FrpClientConfig(
    var host: String = "",
    var tcpPort: String = "15000",
    var udpEnabled: Boolean = true,
    var udpPort: String = "15000",
    var secret: String = "",
    var natType: Int = 2,          // 0 禁用 / 1 对称 / 2 锥形
    var localIp: String = "",
    var threads: String = "4",
    var idleTimeout: String = "600",
    var logLevel: Int = 2,         // 0 trace … 6 off
    var registerKey: String = "",
    val listeners: MutableList<ListenerRule> = mutableListOf(),
    val ssl: SslConfig = SslConfig(),
) {
    /** 三份证书是否都在 filesDir/ssl/ 下 */
    fun sslFilesReady(filesDir: File): Boolean {
        val dir = File(filesDir, "ssl")
        return listOf(ssl.certName, ssl.keyName, ssl.caName)
            .all { it.isNotBlank() && File(dir, it).isFile }
    }

    /** 实际生效的 disable_ssl：开了 TLS 但证书不全时回退 true */
    fun effectiveDisableSsl(filesDir: File): Boolean = !(ssl.enableTls && sslFilesReady(filesDir))

    fun toJson(filesDir: File): JSONObject {
        val listenersJson = JSONArray()
        listeners.forEach { l ->
            listenersJson.put(
                JSONObject()
                    .put("service_name", l.serviceName.trim())
                    .put("listen_host", l.listenHost.trim())
                    .put("listen_port", l.listenPort.toIntOrNull() ?: 0)
                    .put("service_type", l.serviceType)
                    .put("enable_p2p", l.enableP2p && udpEnabled)
            )
        }

        val group = JSONObject()
            .put("register_key", registerKey.trim())
            .put("services", JSONArray()) // 本端不提供 provider 服务
            .put("listeners", listenersJson)

        val sslJson = JSONObject()
            .put("certificate_path", ssl.certName)
            .put("private_key_path", ssl.keyName)
            .put("ca_certificate_path", ssl.caName)
            .put("disable_ssl", effectiveDisableSsl(filesDir))

        return JSONObject()
            .put("threads", threads.toIntOrNull() ?: 4)
            .put("public_server_host", host.trim())
            .put("public_server_tcp_port", tcpPort.toIntOrNull() ?: 0)
            .put("public_server_udp_port", if (udpEnabled) (udpPort.toIntOrNull() ?: 0) else 0)
            .put("traffic_secret", secret) // 密钥不做 trim
            .put("nat_type", natType)
            .put("local_ip", localIp.trim())
            .put("data_channel_idle_timeout_seconds", idleTimeout.toIntOrNull() ?: 600)
            .put("log_output_path", "logs")
            .put("log_program_name", "frp_proxy_client")
            .put("log_level", logLevel)
            .put("enable_console_output", true)
            .put("ssl", sslJson)
            .put("groups", JSONArray().put(group))
    }

    fun toJsonString(filesDir: File): String = toJson(filesDir).toString(2)

    /** 校验，返回中文错误列表；空列表表示通过 */
    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (host.isBlank()) errors += "服务器地址不能为空"
        val tcp = tcpPort.toIntOrNull()
        if (tcp == null || tcp !in 1..65535) errors += "TCP 端口必须是 1~65535"
        if (udpEnabled) {
            val udp = udpPort.toIntOrNull()
            if (udp == null || udp !in 1..65535) errors += "UDP 端口必须是 1~65535（或关闭 P2P）"
        }
        if (secret.isEmpty()) errors += "流量密钥不能为空"
        if (registerKey.isBlank()) errors += "组密钥不能为空"
        val threadsValue = threads.toIntOrNull()
        if (threadsValue == null || threadsValue !in 1..32) errors += "线程数必须是 1~32"
        val idle = idleTimeout.toIntOrNull()
        if (idle == null || idle !in 0..86400) errors += "空闲超时必须是 0~86400 秒"
        if (listeners.isEmpty()) errors += "至少要添加一条访问规则"

        val seen = mutableSetOf<String>()
        listeners.forEachIndexed { index, l ->
            val n = index + 1
            if (l.serviceName.isBlank()) errors += "第 $n 条：服务名不能为空"
            if (l.listenHost.isBlank()) errors += "第 $n 条：监听地址不能为空"
            val port = l.listenPort.toIntOrNull()
            if (port == null || port !in 1024..65535) errors += "第 $n 条：端口必须是 1024~65535"
            val key = "${l.listenHost.trim()}:${port}:${l.serviceType}"
            if (port != null && !seen.add(key)) errors += "第 $n 条：与前面规则端口冲突（$key）"
        }
        return errors
    }

    companion object {
        /** 从已有 client.json 读取；解析失败返回空配置 */
        fun fromJson(text: String): FrpClientConfig {
            val cfg = FrpClientConfig()
            runCatching {
                val json = JSONObject(text)
                cfg.host = json.optString("public_server_host", cfg.host)
                cfg.tcpPort = json.optInt("public_server_tcp_port", 15000).toString()
                val udp = json.optInt("public_server_udp_port", 0)
                cfg.udpEnabled = udp != 0
                cfg.udpPort = if (udp != 0) udp.toString() else "15000"
                cfg.secret = json.optString("traffic_secret", "")
                cfg.natType = json.optInt("nat_type", 2)
                cfg.localIp = json.optString("local_ip", "")
                cfg.threads = json.optInt("threads", 4).toString()
                cfg.idleTimeout = json.optInt("data_channel_idle_timeout_seconds", 600).toString()
                cfg.logLevel = json.optInt("log_level", 2)

                json.optJSONObject("ssl")?.let { s ->
                    cfg.ssl.certName = s.optString("certificate_path", cfg.ssl.certName)
                    cfg.ssl.keyName = s.optString("private_key_path", cfg.ssl.keyName)
                    cfg.ssl.caName = s.optString("ca_certificate_path", cfg.ssl.caName)
                    cfg.ssl.enableTls = !s.optBoolean("disable_ssl", true)
                }

                val groups = json.optJSONArray("groups")
                if (groups != null && groups.length() > 0) {
                    val g = groups.getJSONObject(0)
                    cfg.registerKey = g.optString("register_key", "")
                    val arr = g.optJSONArray("listeners") ?: JSONArray()
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        cfg.listeners += ListenerRule(
                            serviceName = o.optString("service_name", ""),
                            listenHost = o.optString("listen_host", "127.0.0.1"),
                            listenPort = o.optInt("listen_port", 0).let { if (it == 0) "" else it.toString() },
                            serviceType = o.optInt("service_type", 0),
                            enableP2p = o.optBoolean("enable_p2p", true),
                        )
                    }
                }
            }
            return cfg
        }
    }
}
