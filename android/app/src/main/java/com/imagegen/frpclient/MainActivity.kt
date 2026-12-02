package com.imagegen.frpclient

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.imagegen.frpclient.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

/**
 * 单页：配置 client.json → 启动/停止代理 → 看监听入口和日志。
 * 不内置浏览器：代理起来后，用户自己用浏览器访问 127.0.0.1:<listen_port>。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

        lifecycleScope.launch {
            ProxyService.running.collect { running -> renderStatus(running) }
        }
        lifecycleScope.launch {
            ProxyService.logLines.collect { lines ->
                binding.tvLog.text = lines.takeLast(200).joinToString("\n")
                binding.svLog.post { binding.svLog.fullScroll(android.view.View.FOCUS_DOWN) }
            }
        }

        refreshListeners()
    }

    override fun onResume() {
        super.onResume()
        renderStatus(ProxyService.running.value)
    }

    private fun renderStatus(running: Boolean) {
        binding.tvStatus.text = if (running) "运行中" else "已停止"
        binding.tvStatus.setTextColor(
            ContextCompat.getColor(this, if (running) R.color.status_ok else R.color.status_idle)
        )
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

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
