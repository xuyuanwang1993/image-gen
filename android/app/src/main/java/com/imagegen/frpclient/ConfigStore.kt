package com.imagegen.frpclient

import android.content.Context
import org.json.JSONObject
import java.io.File

/** client.json 的文件读写；内容由 FrpConfig 负责生成/校验 */
object ConfigStore {
    private const val FILE_NAME = "client.json"
    const val EXAMPLE_ASSET = "client.example.json"
    const val SSL_DIR = "ssl"
    const val SSL_DEFAULT_DIR = "ssl-default"   // 出厂证书备份（工作目录被删/改坏时恢复）

    fun file(ctx: Context): File = File(ctx.filesDir, FILE_NAME)

    fun sslDir(ctx: Context): File = File(ctx.filesDir, SSL_DIR).apply { mkdirs() }

    fun sslDefaultDir(ctx: Context): File = File(ctx.filesDir, SSL_DEFAULT_DIR).apply { mkdirs() }

    fun read(ctx: Context): String {
        val f = file(ctx)
        return if (f.isFile) f.readText() else example(ctx)
    }

    fun write(ctx: Context, text: String) {
        file(ctx).writeText(text)
    }

    fun example(ctx: Context): String =
        ctx.assets.open(EXAMPLE_ASSET).bufferedReader().use { it.readText() }

    /**
     * 释放内置证书：
     * 1) assets/ssl 下所有证书 -> filesDir/ssl-default/（出厂备份，缺了补）
     * 2) 工作目录 filesDir/ssl/ 缺哪个就从备份恢复
     * 已存在的文件不覆盖，保证用户导入的证书优先。
     */
    fun ensureBundledCerts(ctx: Context) {
        val backup = sslDefaultDir(ctx)
        val work = sslDir(ctx)
        val names = runCatching { ctx.assets.list(SSL_DIR)?.toList().orEmpty() }
            .getOrDefault(emptyList())
        for (name in names) {
            val backupFile = File(backup, name)
            if (!backupFile.isFile || backupFile.length() == 0L) {
                runCatching {
                    ctx.assets.open("$SSL_DIR/$name").use { input ->
                        backupFile.outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
            val workFile = File(work, name)
            if ((!workFile.isFile || workFile.length() == 0L) && backupFile.isFile) {
                runCatching { backupFile.copyTo(workFile, overwrite = true) }
            }
        }
    }

    /** 工作目录里缺指定 CA 时，从出厂备份恢复；返回最终是否就位 */
    fun ensureWorkingCa(ctx: Context, caName: String): Boolean {
        val name = caName.substringAfterLast('/')
        if (name.isBlank()) return false
        val work = File(sslDir(ctx), name)
        if (work.isFile && work.length() > 0) return true
        val backup = File(sslDefaultDir(ctx), name)
        if (!backup.isFile) return false
        return runCatching { backup.copyTo(work, overwrite = true); work.isFile }
            .getOrDefault(false)
    }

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
