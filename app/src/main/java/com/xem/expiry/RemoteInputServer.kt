package com.xem.expiry

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Tiny HTTP server bound to the LAN so a phone on the same Wi-Fi can add playlists.
 * Requests are only accepted when the submitted PIN matches the one shown on the TV.
 */
class RemoteInputServer(
    private val port: Int,
    private val pin: String,
    private val logoPng: ByteArray,
    private val onAdd: (Playlist) -> Unit
) {
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "xem-remote").apply { isDaemon = true }
    }
    private var socket: ServerSocket? = null
    @Volatile private var running = false

    fun start(): Boolean {
        if (running) return true
        return try {
            val s = ServerSocket(port)
            socket = s
            running = true
            pool.execute {
                while (running) {
                    try {
                        val client = s.accept()
                        pool.execute { handle(client) }
                    } catch (_: Exception) {
                        if (!running) break
                    }
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun stop() {
        running = false
        try { socket?.close() } catch (_: Exception) {}
        pool.shutdownNow()
    }

    fun isRunning(): Boolean = running

    private fun handle(client: Socket) {
        try {
            val input = client.getInputStream()
            val header = ByteArrayOutputStream()
            var prev = -1
            while (true) {
                val b = input.read()
                if (b < 0) break
                header.write(b)
                if (prev == 13 && b == 10) {
                    val a = header.toByteArray()
                    if (a.size >= 4 && a[a.size - 4] == 13.toByte() && a[a.size - 3] == 10.toByte()) break
                }
                prev = b
            }
            val lines = String(header.toByteArray(), Charsets.ISO_8859_1).split("\r\n")
            val request = lines.firstOrNull().orEmpty().split(" ")
            val method = request.getOrNull(0) ?: "GET"
            val path = request.getOrNull(1) ?: "/"
            var length = 0
            lines.drop(1).forEach { line ->
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    length = line.substringAfter(':').trim().toIntOrNull() ?: 0
                }
            }
            val bodyBytes = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = input.read(bodyBytes, read, length - read)
                if (n < 0) break
                read += n
            }
            if (path.startsWith("/logo.png")) {
                respondPng(client)
                return
            }
            val form = parseForm(String(bodyBytes, 0, read, Charsets.UTF_8))

            if (method.equals("POST", true) && path.startsWith("/add")) {
                val error = validate(form)
                if (error != null) {
                    respond(client, page("Could not add playlist", "<p>$error</p><p><a href='/'>Back</a></p>"))
                } else {
                    val p = Playlist(
                        UUID.randomUUID().toString(),
                        form["name"]!!.trim(),
                        form["server"]!!.trim(),
                        form["username"]!!.trim(),
                        form["password"]!!
                    )
                    onAdd(p)
                    respond(client, page("Added", "<p>Added <b>${escape(p.name)}</b> to the TV playlist list.</p><p><a href='/'>Add another</a></p>"))
                }
            } else {
                val query = if (path.contains('?')) path.substringAfter('?') else ""
                val pinFromUrl = parseForm(query)["pin"] ?: ""
                respond(client, formPage(escape(pinFromUrl)))
            }
        } catch (_: Exception) {
            try { respond(client, page("Error", "<p>Invalid request.</p><p><a href='/'>Back</a></p>")) } catch (_: Exception) {}
        } finally {
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun validate(form: Map<String, String>): String? {
        if (form["pin"] != pin) return "Wrong PIN. Check the code shown on the TV screen."
        if (form["name"].isNullOrBlank() || form["server"].isNullOrBlank() ||
            form["username"].isNullOrBlank() || form["password"].isNullOrBlank()) {
            return "Complete all four fields."
        }
        val server = form["server"]!!.trim()
        if (!server.startsWith("http://", true) && !server.startsWith("https://", true)) {
            return "Server URL must start with http:// or https://"
        }
        return null
    }

    private fun parseForm(body: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        body.split('&').forEach { pair ->
            val i = pair.indexOf('=')
            if (i > 0) {
                map[URLDecoder.decode(pair.substring(0, i), "UTF-8")] =
                    URLDecoder.decode(pair.substring(i + 1), "UTF-8")
            }
        }
        return map
    }

    private fun respond(client: Socket, html: String) {
        val bytes = html.toByteArray(Charsets.UTF_8)
        val out: OutputStream = client.getOutputStream()
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun respondPng(client: Socket) {
        val out: OutputStream = client.getOutputStream()
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\n" +
            "Content-Length: ${logoPng.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
        out.write(logoPng)
        out.flush()
    }

    private fun escape(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")

    private fun page(title: String, content: String): String = """<!doctype html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${escape(title)} — XEM</title>
<style>
body{font-family:system-ui, sans-serif;background:#090909;color:#eee;margin:0;padding:20px;max-width:560px}
h2{color:#6173FF}a{color:#6173FF} .card{background:#191919;padding:18px;border-radius:10px}
</style></head><body><img src="/logo.png" alt="XEM" style="max-width:100%;height:auto"><h2>Xtream Expiry Manager</h2><div class="card"><h3>${escape(title)}</h3>$content</div></body></html>"""

    private fun formPage(prefilledPin: String): String = """<!doctype html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>XEM Remote Input</title>
<style>
body{font-family:system-ui, sans-serif;background:#090909;color:#eee;margin:0;padding:20px;max-width:560px}
h2{color:#6173FF}label{color:#6173FF;font-size:14px;display:block;margin-top:12px}
input{width:100%;box-sizing:border-box;padding:12px;margin:4px 0;background:#2a2a2a;color:#fff;border:1px solid #444;border-radius:6px;font-size:16px}
button{width:100%;padding:14px;margin-top:18px;background:#6173FF;color:#111;border:0;border-radius:6px;font-size:18px;font-weight:bold}
.card{background:#191919;padding:18px;border-radius:10px}
</style></head><body><img src="/logo.png" alt="XEM" style="max-width:100%;height:auto"><h2>Xtream Expiry Manager</h2>
<div class="card"><form method="post" action="/add">
<label for="pin">PIN shown on the TV</label><input id="pin" name="pin" value="$prefilledPin" required inputmode="numeric">
<label for="name">Playlist name</label><input id="name" name="name" required>
<label for="server">Server URL (https://...)</label><input id="server" name="server" required placeholder="https://example.com:8080">
<label for="username">Xtream username</label><input id="username" name="username" required>
<label for="password">Xtream password</label><input id="password" name="password" type="password" required>
<button type="submit">ADD TO TV</button>
</form></div></body></html>"""

    companion object {
        /** First non-loopback IPv4 address, or 0.0.0.0 if none is available. */
        fun lanAddress(): String {
            try {
                NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { ni ->
                    if (!ni.isUp || ni.isLoopback || ni.isVirtual) return@forEach
                    ni.inetAddresses.toList().forEach { addr ->
                        if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                            return addr.hostAddress ?: "0.0.0.0"
                        }
                    }
                }
            } catch (_: Exception) {}
            return "0.0.0.0"
        }
    }
}
