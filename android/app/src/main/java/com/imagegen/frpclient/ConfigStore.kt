package com.imagegen.frpclient

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 一个本地监听入口（只读展示用：告诉用户哪些端口已经可以访问） */
data class ListenerInfo(
    val serviceName: String,
    val host: String,
    val port: Int,
    val udp: Boolean,
)

/**
 * 配置存取：完整 client.json 原样保存到 filesDir，App 只做校验与解析，
 * 不裁剪字段——和命令行客户端行为保持一致。
 */
object ConfigStore {
    private const val FILE_NAME = "client.json"
    const val EXAMPLE_ASSET = "client.example.json"

    fun file(ctx: Context): File = File(ctx.filesDir, FILE_NAME)

    fun read(ctx: Context): String {
        val f = file(ctx)
        return if (f.isFile) f.readText() else example(ctx)
    }

    fun write(ctx: Context, text: String) {
        file(ctx).writeText(text)
    }

    fun example(ctx: Context): String =
        ctx.assets.open(EXAMPLE_ASSET).bufferedReader().use { it.readText() }

    /** 校验必填字段，返回解析后的 JSON 或可读错误 */
    fun validate(text: String): Result<JSONObject> = runCatching {
        val json = JSONObject(text)
        require(json.optString("public_server_host").isNotBlank()) { "public_server_host 不能为空" }
        require(json.optInt("public_server_tcp_port", 0) in 1..65535) { "public_server_tcp_port 必须是 1~65535" }
        require(json.optString("traffic_secret").isNotBlank()) { "traffic_secret 不能为空" }
        val groups = json.optJSONArray("groups")
        require(groups != null && groups.length() > 0) { "groups 不能为空" }
        for (i in 0 until groups.length()) {
            val g = groups.getJSONObject(i)
            require(g.optString("register_key").isNotBlank()) { "groups[$i].register_key 不能为空" }
        }
        json
    }

    /** 从配置里提取 listeners，用于展示"哪些本地端口可以访问了" */
    fun listeners(text: String): List<ListenerInfo> = runCatching {
        val json = JSONObject(text)
        val groups = json.optJSONArray("groups") ?: return emptyList()
        buildList {
            for (i in 0 until groups.length()) {
                val arr = groups.optJSONObject(i)?.optJSONArray("listeners") ?: continue
                for (j in 0 until arr.length()) {
                    val o = arr.optJSONObject(j) ?: continue
                    val port = o.optInt("listen_port", 0)
                    if (port <= 0) continue
                    add(
                        ListenerInfo(
                            serviceName = o.optString("service_name", "service"),
                            host = o.optString("listen_host", "127.0.0.1"),
                            port = port,
                            udp = o.optInt("service_type", 0) == 1,
                        )
                    )
                }
            }
        }
    }.getOrDefault(emptyList())

    fun pretty(text: String): String = runCatching {
        JSONObject(text).toString(2)
    }.getOrElse { text }

    fun countServices(json: JSONObject): Int {
        var n = 0
        val groups: JSONArray? = json.optJSONArray("groups")
        if (groups != null) for (i in 0 until groups.length()) {
            n += groups.optJSONObject(i)?.optJSONArray("services")?.length() ?: 0
        }
        return n
    }
}
