package com.imagegen.frpclient

import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.imagegen.frpclient.databinding.ActivityMainBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

/**
 * 单页：配置 client.json → 启动/停止代理 → 看监听入口和日志。
 * 不内置浏览器：代理起来后，用户自己用浏览器访问 127.0.0.1:<listen_port>。
 *
 * 刻意只用平台控件（不依赖 AppCompat/Material），少一层主题/资源坑；
 * onCreate 全流程包在 try/catch 里，出错直接把堆栈画到屏幕上，方便反馈。
 */
class MainActivity : Activity() {

    private lateinit var binding: ActivityMainBinding
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        try {
            super.onCreate(savedInstanceState)
        } catch (t: Throwable) {
            showCrash(t)
            return
        }
        try {
            setup()
        } catch (t: Throwable) {
            showCrash(t)
        }
    }

    private fun setup() {
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        askNotificationPermission()

        binding.etConfig.setText(ConfigStore.read(this))
        binding.btnSave.setOnClickListener { saveConfig(showToast = true) }
        binding.btnFormat.setOnClickListener {
            binding.etConfig.setText(ConfigStore.pretty(binding.etConfig.text.toString()))
        }
        binding.btnReset.setOnClickListener {
            binding.etConfig.setText(ConfigStore.example(this))
            toast("已填入示例配置")
        }
        binding.btnToggle.setOnClickListener { toggleProxy() }
        binding.btnClearLog.setOnClickListener { ProxyService.clearLog() }

        scope.launch {
            ProxyService.running.collect { running -> renderStatus(running) }
        }
        scope.launch {
            ProxyService.logLines.collect { lines ->
                binding.tvLog.text = lines.takeLast(200).joinToString("\n")
                binding.svLog.post { binding.svLog.fullScroll(View.FOCUS_DOWN) }
            }
        }

        showPreviousCrashIfAny()
        refreshListeners()
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) renderStatus(ProxyService.running.value)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun renderStatus(running: Boolean) {
        binding.tvStatus.text = if (running) "运行中" else "已停止"
        binding.tvStatus.setTextColor(getColor(if (running) R.color.status_ok else R.color.status_idle))
        binding.btnToggle.text = if (running) "停止代理" else "启动代理"
    }

    private fun toggleProxy() {
        if (ProxyService.running.value) {
            ProxyService.stop(this)
            return
        }
        if (!saveConfig(showToast = false)) return
        ProxyService.start(this)
    }

    /** 校验并写入 client.json；返回是否成功 */
    private fun saveConfig(showToast: Boolean): Boolean {
        val text = binding.etConfig.text.toString()
        val result = ConfigStore.validate(text)
        if (result.isFailure) {
            toast("配置无效：${result.exceptionOrNull()?.message}")
            return false
        }
        ConfigStore.write(this, text)
        refreshListeners()
        if (showToast) toast("已保存到 ${ConfigStore.file(this).name}")
        return true
    }

    private fun refreshListeners() {
        val listeners = ConfigStore.listeners(binding.etConfig.text.toString())
        binding.tvListeners.text = if (listeners.isEmpty()) {
            "（配置里没有 listeners，代理启动后不会在本机开端口）"
        } else {
            listeners.joinToString("\n") { l ->
                val scheme = if (l.udp) "udp" else "http"
                "${l.serviceName}  →  $scheme://${l.host}:${l.port}"
            }
        }
    }

    /** 上次崩溃的堆栈贴进日志区，提示用户截图反馈 */
    private fun showPreviousCrashIfAny() {
        val f = File(filesDir, "crash.log")
        if (!f.isFile) return
        val text = runCatching { f.readText() }.getOrDefault("")
        runCatching { f.delete() }
        if (text.isNotBlank()) {
            ProxyService.appendLog("[上次启动崩溃]\n$text")
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1001)
        }
    }

    /** 兜底：把异常堆栈直接画到屏幕上（不依赖任何第三方控件） */
    private fun showCrash(t: Throwable) {
        Log.e("FrpClient", "startup crash", t)
        val text = "启动失败：\n\n" + Log.getStackTraceString(t)
        val tv = TextView(this).apply {
            this.text = text
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(32, 48, 32, 48)
            gravity = Gravity.START
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0F1116"))
            addView(tv)
        }
        runCatching { setContentView(scroll) }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
