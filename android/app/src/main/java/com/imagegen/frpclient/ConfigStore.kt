package com.imagegen.frpclient

import android.content.Context
import org.json.JSONObject
import java.io.File

/** client.json 的文件读写；内容由 FrpConfig 负责生成/校验 */
object ConfigStore {
    private const val FILE_NAME = "client.json"
    const val EXAMPLE_ASSET = "client.example.json"
    const val SSL_DIR = "ssl"

    fun file(ctx: Context): File = File(ctx.filesDir, FILE_NAME)

    fun sslDir(ctx: Context): File = File(ctx.filesDir, SSL_DIR).apply { mkdirs() }

    fun read(ctx: Context): String {
        val f = file(ctx)
        return if (f.isFile) f.readText() else example(ctx)
    }

    fun write(ctx: Context, text: String) {
        file(ctx).writeText(text)
    }

    fun example(ctx: Context): String =
        ctx.assets.open(EXAMPLE_ASSET).bufferedReader().use { it.readText() }

    /** 启动前的最低限度检查（详细校验在界面保存时做） */
    fun validate(text: String): Result<Unit> = runCatching {
        val json = JSONObject(text)
        require(json.optString("public_server_host").isNotBlank()) { "public_server_host 为空" }
        require(json.optInt("public_server_tcp_port", 0) in 1..65535) { "public_server_tcp_port 非法" }
        require(json.optString("traffic_secret").isNotEmpty()) { "traffic_secret 为空" }
        val groups = json.optJSONArray("groups")
        require(groups != null && groups.length() > 0) { "groups 为空" }
        val g = groups.getJSONObject(0)
        require(g.optString("register_key").isNotBlank()) { "register_key 为空" }
        val listeners = g.optJSONArray("listeners")
        require(listeners != null && listeners.length() > 0) { "没有 listeners" }
    }
}
