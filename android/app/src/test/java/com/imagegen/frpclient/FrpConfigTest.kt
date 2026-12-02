package com.imagegen.frpclient

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 只做 accessor：services 恒空；TLS 只需要 CA */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FrpConfigTest {

    @Test
    fun json_is_accessor_only_and_ca_based() {
        val cfg = FrpClientConfig(host = "1.2.3.4", secret = "s", registerKey = "k")
        cfg.listeners += ListenerRule(serviceName = "web", listenPort = "18080")
        val json = cfg.toJson(File("/nonexistent"))

        val ssl = json.getJSONObject("ssl")
        assertEquals("", ssl.getString("certificate_path"))
        assertEquals("", ssl.getString("private_key_path"))
        assertEquals("ssl/ca_root.crt", ssl.getString("ca_certificate_path"))

        val group = json.getJSONArray("groups").getJSONObject(0)
        assertEquals(0, group.getJSONArray("services").length())
        assertEquals(1, group.getJSONArray("listeners").length())
        assertEquals("web", group.getJSONArray("listeners").getJSONObject(0).getString("service_name"))
    }

    @Test
    fun missing_ca_falls_back_to_plaintext() {
        val cfg = FrpClientConfig(host = "1.2.3.4", secret = "s", registerKey = "k")
        cfg.listeners += ListenerRule(serviceName = "web", listenPort = "18080")
        assertEquals(true, cfg.effectiveDisableSsl(File("/nonexistent")))
    }
}
