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
    }
}
