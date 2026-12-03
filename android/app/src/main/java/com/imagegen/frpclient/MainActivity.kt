package com.imagegen.frpclient

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.imagegen.frpclient.databinding.ActivityMainBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * 表单式客户端配置（只做 accessor）：
 * 服务器 → 组密钥 → 访问规则列表 → 高级 → TLS 证书；保存时生成 client.json。
 */
class MainActivity : Activity() {

    private companion object {
        const val REQ_CA = 2003
        const val REQ_EXPORT_LOG = 2004
        const val TAG = "FrpClient"
    }

    private lateinit var binding: ActivityMainBinding
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var model = FrpClientConfig()
    private val rows = mutableListOf<RowHolder>()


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

        ConfigStore.ensureBundledCerts(this)
        model = runCatching { FrpClientConfig.fromJson(ConfigStore.read(this)) }
            .getOrElse { FrpClientConfig() }
        if (model.listeners.isEmpty()) model.listeners.add(ListenerRule())

        bindModelToViews()
        wireActions()

        scope.launch { ProxyService.running.collect { renderStatus(it) } }
        scope.launch {
            ProxyService.logLines.collect { lines ->
                binding.tvLog.text = lines.takeLast(300).joinToString("\n")
                binding.svLog.post { binding.svLog.fullScroll(View.FOCUS_DOWN) }
            }
        }
        showPreviousCrashIfAny()
        refreshLocalIp()
    }

    // ------------------------------------------------------------ 绑定/收集

    private fun bindModelToViews() {
        binding.etHost.setText(model.host)
        binding.etTcpPort.setText(model.tcpPort)
        binding.etUdpPort.setText(model.udpPort)
        binding.swUdp.isChecked = model.udpEnabled
        binding.etSecret.setText(model.secret)
        binding.etRegisterKey.setText(model.registerKey)
        binding.etLocalIp.setText(model.localIp)
        binding.etThreads.setText(model.threads)
        binding.etIdleTimeout.setText(model.idleTimeout)
        binding.spNatType.setSelection(model.natType.coerceIn(0, 2), false)
        binding.spLogLevel.setSelection(model.logLevel.coerceIn(0, 6), false)
        binding.swTls.isChecked = model.ssl.enableTls

        binding.containerListeners.removeAllViews()
        rows.clear()
        model.listeners.forEach { addRow(it) }
        renderUdpDependentState()
        refreshTlsState()
    }

    private fun collectFromViews() {
        model.host = binding.etHost.text.toString().trim()
            .removePrefix("https://").removePrefix("http://").trimEnd('/')
        model.tcpPort = binding.etTcpPort.text.toString().trim()
        model.udpEnabled = binding.swUdp.isChecked
        model.udpPort = binding.etUdpPort.text.toString().trim()
        model.secret = binding.etSecret.text.toString()
        model.registerKey = binding.etRegisterKey.text.toString().trim()
        model.localIp = binding.etLocalIp.text.toString().trim()
        model.threads = binding.etThreads.text.toString().trim()
        model.idleTimeout = binding.etIdleTimeout.text.toString().trim()
        model.natType = binding.spNatType.selectedItemPosition
        model.logLevel = binding.spLogLevel.selectedItemPosition
        model.ssl.enableTls = binding.swTls.isChecked

        model.listeners.clear()
        rows.forEach { model.listeners.add(it.read()) }
    }

    // ------------------------------------------------------------ 访问规则行

    inner class RowHolder(val view: View) {
        val etName: EditText = view.findViewById(R.id.etServiceName)
        val btnDelete: Button = view.findViewById(R.id.btnDelete)
        val spHost: Spinner = view.findViewById(R.id.spHost)
        val etPort: EditText = view.findViewById(R.id.etPort)
        val btnAuto: Button = view.findViewById(R.id.btnAutoPort)
        val etCustomHost: EditText = view.findViewById(R.id.etCustomHost)
        val spType: Spinner = view.findViewById(R.id.spType)
        val swP2p: Switch = view.findViewById(R.id.swP2p)

        fun apply(rule: ListenerRule) {
            etName.setText(rule.serviceName)
            etPort.setText(rule.listenPort)
            spType.setSelection(rule.serviceType.coerceIn(0, 1), false)
            swP2p.isChecked = rule.enableP2p
            when (rule.listenHost) {
                "127.0.0.1" -> {
                    spHost.setSelection(0, false)
                    etCustomHost.visibility = View.GONE
                }
                "0.0.0.0" -> {
                    spHost.setSelection(1, false)
                    etCustomHost.visibility = View.GONE
                }
                else -> {
                    spHost.setSelection(2, false)
                    etCustomHost.setText(rule.listenHost)
                    etCustomHost.visibility = View.VISIBLE
                }
            }
        }

        fun read(): ListenerRule = ListenerRule(
            serviceName = etName.text.toString().trim(),
            listenHost = when (spHost.selectedItemPosition) {
                0 -> "127.0.0.1"
                1 -> "0.0.0.0"
                else -> etCustomHost.text.toString().trim()
            },
            listenPort = etPort.text.toString().trim(),
            serviceType = spType.selectedItemPosition,
            enableP2p = swP2p.isChecked,
        )

        fun wire() {
            spHost.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, v: View?, position: Int, id: Long) {
                    etCustomHost.visibility = if (position == 2) View.VISIBLE else View.GONE
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            }
            btnDelete.setOnClickListener {
                binding.containerListeners.removeView(view)
                rows.remove(this)
            }
            btnAuto.setOnClickListener {
                val port = findFreePort()
                if (port == null) {
                    toast("没找到空闲端口")
                } else {
                    etPort.setText(port.toString())
                }
            }
        }
    }

    private fun addRow(rule: ListenerRule) {
        val view = layoutInflater.inflate(R.layout.item_listener, binding.containerListeners, false)
        val holder = RowHolder(view)
        holder.apply(rule)
        holder.wire()
        binding.containerListeners.addView(view)
        rows.add(holder)
        renderUdpDependentState()
    }

    /** 从 18080 起找一个能 bind 且没被占用的端口 */
    private fun findFreePort(): Int? {
        val used = rows.mapNotNull { it.etPort.text.toString().toIntOrNull() }.toSet()
        for (port in 18080..18180) {
            if (port in used) continue
            try {
                ServerSocket().use { it.bind(InetSocketAddress("127.0.0.1", port)); return port }
            } catch (_: Exception) {
                // 占用，继续
            }
        }
        return null
    }

    private fun renderUdpDependentState() {
        val udpOn = binding.swUdp.isChecked
        binding.etUdpPort.isEnabled = udpOn
        rows.forEach { holder ->
            holder.swP2p.isEnabled = udpOn
            holder.swP2p.alpha = if (udpOn) 1f else 0.5f
        }
    }

    // ------------------------------------------------------------ TLS

    private fun refreshTlsState() {
        if (model.ssl.enableTls) {
            // 工作目录缺证书时从出厂备份恢复；用户导入的优先，不会被覆盖
            ConfigStore.ensureBundledCerts(this)
            ConfigStore.ensureWorkingCa(this, model.ssl.caName)
        }
        val dir = ConfigStore.sslDir(this)
        val bare = model.ssl.caName.substringAfterLast('/')
        val f = File(dir, bare)
        binding.tvCaState.text = when {
            bare.isBlank() -> "CA 根证书：未选择"
            f.isFile -> "CA 根证书：$bare（${f.length() / 1024} KB）"
            else -> "CA 根证书：$bare（缺失，可从出厂备份恢复）"
        }

        binding.tvTlsState.text = when {
            !model.ssl.enableTls -> "TLS：已关闭，明文连接"
            f.isFile -> "TLS：已启用，CA 就绪"
            else -> "TLS：证书缺失，启动时会回退明文"
        }
    }

    private fun pickFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(intent, REQ_CA)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQ_EXPORT_LOG -> {
                data?.data?.let { uri -> writeLogExport(uri) }
                return
            }
            REQ_CA -> {
                val uri = data?.data ?: return
                importCa(uri)
            }
        }
    }

    private fun importCa(uri: Uri) {
        val displayName = queryDisplayName(uri) ?: "ca_root.crt"
        val target = File(ConfigStore.sslDir(this), displayName)
        val copied = runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } != null
        }.getOrDefault(false)
        if (!copied) {
            toast("读取文件失败")
            return
        }
        val head = runCatching {
            target.inputStream().use { input ->
                val buf = ByteArray(128)
                val n = input.read(buf)
                if (n <= 0) "" else String(buf, 0, n, Charsets.UTF_8)
            }
        }.getOrDefault("")
        if (!head.contains("-----BEGIN")) {
            AlertDialog.Builder(this)
                .setTitle("文件格式提醒")
                .setMessage("$displayName 看起来不是 PEM 格式（没有 -----BEGIN）。确定要使用吗？")
                .setPositiveButton("用") { _, _ -> applyPicked(displayName) }
                .setNegativeButton("取消") { _, _ -> target.delete() }
                .show()
            return
        }
        applyPicked(displayName)
    }

    private fun applyPicked(name: String) {
        model.ssl.caName = name
        refreshTlsState()
        toast("已导入 $name")
    }

    private fun queryDisplayName(uri: Uri): String? {
        var cursor: Cursor? = null
        return try {
            cursor = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (cursor != null && cursor.moveToFirst()) cursor.getString(0) else null
        } catch (_: Exception) {
            null
        } finally {
            cursor?.close()
        }
    }

    // ------------------------------------------------------------ 动作

    private fun wireActions() {
        binding.btnToggle.setOnClickListener { toggleProxy() }
        binding.btnSave.setOnClickListener { if (save(showToast = true)) toast("已保存") }
        binding.btnPreview.setOnClickListener { previewJson() }
        binding.btnExportLog.setOnClickListener { exportLogs() }
        binding.btnClearLog.setOnClickListener { ProxyService.clearLog() }
        binding.btnAddListener.setOnClickListener { addRow(ListenerRule()) }
        binding.swUdp.setOnCheckedChangeListener { _, _ -> renderUdpDependentState() }
        binding.swTls.setOnCheckedChangeListener { _, checked ->
            model.ssl.enableTls = checked
            refreshTlsState()
        }
        binding.tvAdvancedToggle.setOnClickListener {
            val show = binding.groupAdvanced.visibility != View.VISIBLE
            binding.groupAdvanced.visibility = if (show) View.VISIBLE else View.GONE
            binding.tvAdvancedToggle.text = if (show) "高级设置（点击收起）" else "高级设置（点击展开）"
        }
        binding.btnShowSecret.setOnClickListener {
            val showing = binding.etSecret.inputType and InputType.TYPE_TEXT_VARIATION_PASSWORD == 0
            binding.etSecret.inputType = if (showing) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            }
            binding.btnShowSecret.text = if (showing) "隐藏" else "显示"
        }
        binding.btnPickCa.setOnClickListener { pickFile() }
        binding.btnTestConn.setOnClickListener { runConnectivityTest() }
    }

    /** DNS → TCP → TLS 三层探测，直接在手机上定位连不上的原因 */
    private fun runConnectivityTest() {
        collectFromViews()
        val host = model.host
        val port = model.tcpPort.toIntOrNull() ?: 0
        if (host.isBlank()) {
            toast("先填服务器地址")
            return
        }
        binding.btnTestConn.isEnabled = false
        binding.btnTestConn.text = "测试中…"
        scope.launch {
            val ca = File(ConfigStore.sslDir(this@MainActivity), model.ssl.caName)
            val result = withContext(Dispatchers.IO) {
                ConnectionTester.test(host, port, ca.takeIf { model.ssl.enableTls })
            }
            binding.btnTestConn.isEnabled = true
            binding.btnTestConn.text = "测试服务器连通性（DNS → TCP → TLS）"
            AlertDialog.Builder(this@MainActivity)
                .setTitle(if (result.ok) "连接正常" else "连接失败")
                .setMessage(result.detail)
                .setPositiveButton("知道了", null)
                .show()
        }
    }

    private fun save(showToast: Boolean): Boolean {
        collectFromViews()
        val errors = model.validate()
        if (errors.isNotEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("配置有问题")
                .setMessage(errors.joinToString("\n"))
                .setPositiveButton("知道了", null)
                .show()
            return false
        }
        val secret = binding.etSecret.text.toString()
        if (secret.isNotEmpty() && secret != secret.trim()) {
            toast("注意：密钥首尾有空白字符，已按原样保存")
        }
        ConfigStore.write(this, model.toJsonString(filesDir))
        refreshTlsState()
        if (showToast) Log.i(TAG, "config saved")
        return true
    }

    private fun previewJson() {
        collectFromViews()
        val text = model.toJsonString(filesDir)
        val tv = TextView(this).apply {
            this.text = text
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(Color.parseColor("#E8EBF1"))
            setPadding(32, 24, 32, 24)
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply {
            addView(tv)
            setBackgroundColor(Color.parseColor("#0F1116"))
        }
        AlertDialog.Builder(this)
            .setTitle("将要写入的 client.json")
            .setView(scroll)
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun exportLogs() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "frp-proxy-log.txt")
        }
        startActivityForResult(intent, REQ_EXPORT_LOG)
    }

    private fun writeLogExport(uri: Uri) {
        val dir = File(filesDir, "logs")
        val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()
        val content = buildString {
            if (files.isEmpty()) {
                appendLine("（没有找到日志文件：${dir.absolutePath}）")
            } else {
                files.forEach { f ->
                    appendLine("===== ${f.name} =====")
                    runCatching { f.readLines().takeLast(2000).forEach { appendLine(it) } }
                    appendLine()
                }
            }
            appendLine("===== 应用内日志 =====")
            ProxyService.logLines.value.takeLast(500).forEach { appendLine(it) }
        }
        runCatching {
            contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) }
        }.onSuccess { toast("日志已导出") }
            .onFailure { toast("导出失败：${it.message}") }
    }

    private fun toggleProxy() {
        if (ProxyService.running.value) {
            ProxyService.stop(this)
            return
        }
        if (!save(showToast = false)) return
        ProxyService.start(this)
    }

    /** 显示当前 Wi-Fi/网络的 IPv4，方便别人用 局域网地址 访问本机端口 */
    private fun refreshLocalIp() {
        val info = NetInfo.current(this)
        binding.tvLocalIp.text = when {
            info == null -> "本机 IP：未连接到网络"
            info.isWifi -> "Wi-Fi IP：${info.ip}"
            else -> "当前网络 IP：${info.ip}（非 Wi-Fi）"
        }
    }

    private fun renderStatus(running: Boolean) {
        binding.tvStatus.text = if (running) "运行中" else "已停止"
        binding.tvStatus.setTextColor(getColor(if (running) R.color.status_ok else R.color.status_idle))
        binding.btnToggle.text = if (running) "停止代理" else "启动代理"
    }

    private fun showPreviousCrashIfAny() {
        val f = File(filesDir, "crash.log")
        if (!f.isFile) return
        val text = runCatching { f.readText() }.getOrDefault("")
        runCatching { f.delete() }
        if (text.isNotBlank()) ProxyService.appendLog("[上次启动崩溃]\n$text")
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1001)
        }
    }

    private fun showCrash(t: Throwable) {
        Log.e(TAG, "startup crash", t)
        val tv = TextView(this).apply {
            text = "启动失败：\n\n" + Log.getStackTraceString(t)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            setPadding(32, 48, 32, 48)
            gravity = Gravity.START
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0F1116"))
            addView(tv, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        runCatching { setContentView(scroll) }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) {
            renderStatus(ProxyService.running.value)
            refreshLocalIp()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** 供 Spinner 使用（ArrayAdapter 部分场景需要） */
    @Suppress("unused")
    private fun entriesAdapter(resId: Int) =
        ArrayAdapter.createFromResource(this, resId, android.R.layout.simple_spinner_item)
}
