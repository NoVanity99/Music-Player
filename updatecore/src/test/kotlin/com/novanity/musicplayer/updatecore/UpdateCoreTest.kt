package com.novanity.musicplayer.updatecore

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class UpdateCoreTest {
    private fun res(name: String) = File(javaClass.classLoader.getResource(name)!!.toURI())

    @Test
    fun verifiesOpenSslSignatureAndRejectsTampering() {
        val pub = res("public.b64").readText().trim()
        val data = res("manifest.json").readBytes()
        val sig = res("manifest.json.sig").readText()
        assertTrue(UpdateCore.verifyEd25519(pub, data, sig), "signature made by `openssl pkeyutl -sign` verifies")
        val tampered = data.copyOf().also { it[it.size - 3] = '8'.code.toByte() }
        assertFalse(UpdateCore.verifyEd25519(pub, tampered, sig), "edited manifest is rejected")
        assertFalse(UpdateCore.verifyEd25519(pub, data, "AAAA"), "garbage signature is rejected")
    }

    @Test
    fun sha256MatchesKnownValue() {
        val f = File.createTempFile("sha", ".bin").apply { writeText("abc"); deleteOnExit() }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", UpdateCore.sha256(f))
    }

    /** Vanity Music Server is plain http at the owner's internet address, not just 127.0.0.1. */
    @Test
    fun fetchesFromAPlainHttpServerElsewhere() {
        val server = java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("0.0.0.0"))
        val thread = Thread {
            server.accept().use { s ->
                val reader = s.getInputStream().bufferedReader()
                while (reader.readLine()?.isNotEmpty() == true) Unit
                val body = """{"version":"abc"}"""
                s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
            }
        }.apply { isDaemon = true; start() }
        try {
            // 127.0.0.2 reaches this machine but isn't an address the old "local only" rule allowed.
            val (status, body) = UpdateCore.getText("http://127.0.0.2:${server.localPort}/library/version", "test")
            assertEquals(200, status)
            assertEquals("""{"version":"abc"}""", body)
        } finally {
            thread.join(5_000)
            server.close()
        }
        assertFailsWith<IllegalArgumentException> { UpdateCore.getText("file:///etc/hosts", "test") }
    }
}
