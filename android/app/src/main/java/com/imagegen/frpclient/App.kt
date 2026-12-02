package com.imagegen.frpclient

import android.app.Application
import android.util.Log
import java.io.File

/**
 * 只做一件事：兜底记录未捕获异常。
 * 写 filesDir/crash.log，同时打到 logcat（tag: FrpClient）。
 */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                File(filesDir, "crash.log").writeText(
                    "time=${System.currentTimeMillis()}\n" + Log.getStackTraceString(error)
                )
            }
            Log.e("FrpClient", "uncaught", error)
            previous?.uncaughtException(thread, error)
        }
    }
}
