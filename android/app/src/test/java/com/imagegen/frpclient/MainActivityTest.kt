package com.imagegen.frpclient

import android.widget.TextView
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 在 JVM 上真正 inflate 布局并走一遍 onCreate，能挡住 InflateException 一类启动崩溃 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MainActivityTest {

    @Test
    fun activity_inflates_and_starts() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertNotNull(activity)

        // 主界面应该在：状态文字存在且不是崩溃页
        val status = activity.findViewById<TextView>(R.id.tvStatus)
        assertNotNull("主界面没有 inflate 出来（可能崩溃页）", status)
        assertTrue("状态文字异常：${status?.text}", status!!.text.contains("停") || status.text.contains("运行"))

        // 内置证书应被释放到 filesDir/ssl
        val sslDir = java.io.File(activity.filesDir, "ssl")
        for (name in listOf("ca_root.crt")) {
            val f = java.io.File(sslDir, name)
            assertTrue("证书未释放：$name", f.isFile && f.length() > 0)
        }
        val localIp = activity.findViewById<TextView>(R.id.tvLocalIp)
        assertNotNull("缺少本机 IP 行", localIp)
        assertTrue("本机 IP 文案异常：${localIp?.text}", localIp!!.text.contains("IP"))

        val caState = activity.findViewById<TextView>(R.id.tvCaState)
        assertNotNull("缺少 CA 状态行", caState)
        assertTrue("CA 状态异常：${caState?.text}", caState!!.text.contains("ca_root.crt"))
        assertTrue("CA 路径不该带目录：${caState.text}", !caState.text.contains("ssl/"))
        assertTrue("缺少出厂备份证书", java.io.File(activity.filesDir, "ssl-default/ca_root.crt").isFile)

        val tlsState = activity.findViewById<TextView>(R.id.tvTlsState)
        assertTrue("TLS 状态异常：${tlsState?.text}", tlsState!!.text.contains("CA 就绪"))
    }
}
