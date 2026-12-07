package sk.domov.ovladanie

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection

/** Jedno spoločné HTTP(S) volanie cez HttpURLConnection (Tuya cloud, Honeywell, počasie). */
object Http {
    class Reply(val code: Int, val body: String, val retryAfter: String? = null)

    /**
     * Odošle požiadavku a vráti kód a telo (pri chybe 4xx/5xx telo chybovej odpovede).
     * [open] umožní otvoriť spojenie cez konkrétnu sieť (počasie cez mobilné dáta).
     */
    fun send(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        connectMs: Int = 10_000,
        readMs: Int = 15_000,
        open: (URL) -> URLConnection = { it.openConnection() },
    ): Reply {
        val c = open(URL(url)) as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = connectMs
            c.readTimeout = readMs
            c.useCaches = false
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            return Reply(code, text, c.getHeaderField("Retry-After"))
        } finally {
            c.disconnect()
        }
    }

    class BytesReply(val code: Int, val body: ByteArray, val headers: Map<String, String> = emptyMap())

    /** POST/PUT binárneho tela (príloha chatu). */
    fun sendBytes(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        connectMs: Int = 15_000,
        readMs: Int = 30_000,
    ): Reply {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = connectMs
            c.readTimeout = readMs
            c.useCaches = false
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            return Reply(code, text, c.getHeaderField("Retry-After"))
        } finally {
            c.disconnect()
        }
    }

    /** Znaková sada z hlavičky Content-Type („text/html; charset=windows-1250“), inak UTF-8. */
    fun charsetOf(contentType: String?): java.nio.charset.Charset {
        val name = contentType.orEmpty().split(';').map { it.trim() }
            .firstOrNull { it.startsWith("charset=", ignoreCase = true) }
            ?.substringAfter('=')?.trim('"', '\'', ' ')
        return runCatching { if (name.isNullOrBlank()) Charsets.UTF_8 else java.nio.charset.Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
    }

    /**
     * GET webovej stránky (import receptu): najviac [maxBytes] (zvyšok sa zahodí, aby obrovská stránka nezahltila pamäť)
     * a text podľa znakovej sady servera (staršie slovenské weby posielajú windows-1250).
     */
    fun getPage(url: String, headers: Map<String, String> = emptyMap(), maxBytes: Int = 3_000_000, connectMs: Int = 10_000, readMs: Int = 20_000): Reply {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "GET"
            c.connectTimeout = connectMs
            c.readTimeout = readMs
            c.useCaches = false
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val bytes = stream?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (out.size() < maxBytes) {
                    val n = input.read(buf, 0, minOf(buf.size, maxBytes - out.size()))
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            } ?: ByteArray(0)
            return Reply(code, String(bytes, charsetOf(c.contentType)), c.getHeaderField("Retry-After"))
        } finally {
            c.disconnect()
        }
    }

    /** Stiahne telo do súboru (príloha). Vráti HTTP kód. */
    fun downloadTo(url: String, dest: java.io.File, headers: Map<String, String> = emptyMap(), connectMs: Int = 15_000, readMs: Int = 60_000): Int {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "GET"
            c.connectTimeout = connectMs
            c.readTimeout = readMs
            c.useCaches = false
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            dest.parentFile?.mkdirs()
            val tmp = java.io.File(dest.parentFile, dest.name + ".tmp")
            stream?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (code in 200..299) {
                if (dest.exists()) dest.delete()
                tmp.renameTo(dest)
            } else {
                tmp.delete()
            }
            return code
        } finally {
            c.disconnect()
        }
    }
}
