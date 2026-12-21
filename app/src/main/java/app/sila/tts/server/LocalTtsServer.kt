package app.sila.tts.server

import android.content.Context
import android.util.Log
import app.sila.tts.SilaApp
import app.sila.tts.debug.SilaLog
import app.sila.tts.audio.WavIo
import app.sila.tts.engine.EngineManager
import app.sila.tts.engine.SynthPipeline
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Shared state read by the Settings UI (which polls it). */
object ServerState {
    @Volatile var running: Boolean = false
    @Volatile var url: String = ""
    @Volatile var lastError: String = ""
}

/**
 * Tiny dependency-free HTTP server (java.net.ServerSocket) for the local TTS API.
 * Every response carries permissive CORS headers (`Access-Control-Allow-Origin: *`)
 * and OPTIONS preflight is answered, so browsers on the LAN can call it directly.
 *
 * Routes:
 *   GET  /                      Web UI (assets/web/index.html)
 *   GET  /health                {"status":"ok",...}
 *   GET  /v1/models             OpenAI-style model list
 *   GET  /v1/voices             voice list (also ?format=openai)
 *   POST /v1/audio/speech       OpenAI-compatible {model,input,voice,speed,response_format:"wav"|"pcm"}
 *   POST /tts                   {text,voice,speed,temperature,seed} -> audio/wav
 *   POST /api/speak             Cilla demo compatible {text,voice,temp,seed} -> audio/wav
 *   GET  /docs                  API documentation page
 * One synthesis at a time (the pipeline is single-file); connections are cheap threads.
 */
class LocalTtsServer(private val context: Context) {

    private val app = context.applicationContext as SilaApp
    private val running = AtomicBoolean(false)
    private var socket: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "sila-http").apply { isDaemon = true } }
    private val synthLock = Any()

    @Volatile var boundPort: Int = -1
        private set

    fun start(port: Int, lan: Boolean) {
        if (!running.compareAndSet(false, true)) return
        Thread({
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                val addr = if (lan) InetSocketAddress(port) else InetSocketAddress("127.0.0.1", port)
                ss.bind(addr)
                socket = ss
                boundPort = ss.localPort
                val host = if (lan) lanIp() ?: "127.0.0.1" else "127.0.0.1"
                ServerState.url = "http://$host:${ss.localPort}"
                ServerState.running = true
                ServerState.lastError = ""
                Log.i(TAG, "listening on ${ServerState.url}")
                SilaLog.i(TAG, "listening on ${ServerState.url}")
                while (running.get()) {
                    try {
                        val client = ss.accept()
                        pool.execute { handle(client) }
                    } catch (e: Exception) {
                        if (running.get()) Log.w(TAG, "accept failed", e)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "server failed", e)
                SilaLog.e(TAG, "server failed to start", e)
                ServerState.lastError = e.message ?: "server error"
                running.set(false)
            } finally {
                ServerState.running = false
            }
        }, "sila-server").start()
    }

    fun stop() {
        running.set(false)
        try { socket?.close() } catch (_: Exception) { }
        socket = null
        ServerState.running = false
    }

    private fun lanIp(): String? {
        try {
            val ifaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (!a.isLoopbackAddress && a is java.net.Inet4Address) return a.hostAddress
                }
            }
        } catch (_: Exception) { }
        return null
    }

    private data class Request(val method: String, val path: String, val query: Map<String, String>, val body: ByteArray)

    private fun handle(client: Socket) {
        try {
            client.use { sock ->
                val input = BufferedInputStream(sock.getInputStream())
                val req = readRequest(input) ?: return
                val (status, contentType, body) = route(req)
                writeResponse(sock, status, contentType, body)
            }
        } catch (e: Exception) {
            Log.w(TAG, "connection error", e)
        }
    }

    private fun readRequest(input: java.io.InputStream): Request? {
        val head = ByteArrayOutputStream()
        var matched = 0 // \r\n\r\n
        val target = byteArrayOf(13, 10, 13, 10)
        var b: Int
        var contentLength = 0
        val headerBuf = StringBuilder()
        var inHeaders = true
        val bodyBuf = ByteArrayOutputStream()
        var remaining = -1
        while (input.read().also { b = it } >= 0) {
            if (inHeaders) {
                head.write(b)
                headerBuf.append(b.toChar())
                if (b == target[matched].toInt()) {
                    matched++
                    if (matched == 4) {
                        inHeaders = false
                        val headStr = headerBuf.toString()
                        headStr.lines().forEach { line ->
                            val t = line.trim()
                            if (t.lowercase().startsWith("content-length:")) {
                                contentLength = t.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                        }
                        remaining = contentLength
                        if (remaining <= 0) break
                    }
                } else matched = if (b == 13) 1 else 0
            } else {
                bodyBuf.write(b)
                if (--remaining <= 0) break
            }
        }
        if (head.size() == 0) return null
        val lines = headerBuf.toString().lines()
        if (lines.isEmpty()) return null
        val first = lines[0].trim().split(" ").filter { it.isNotEmpty() }
        if (first.size < 2) return null
        val method = first[0].uppercase()
        val rawPath = first[1]
        val path = rawPath.substringBefore('?')
        val query = mutableMapOf<String, String>()
        rawPath.substringAfter('?', "").split('&').forEach { kv ->
            if (kv.contains('=')) query[kv.substringBefore('=')] = java.net.URLDecoder.decode(kv.substringAfter('='), "UTF-8")
        }
        return Request(method, path, query, bodyBuf.toByteArray())
    }

    private fun route(req: Request): Triple<Int, String, ByteArray> {
        return try {
            when {
                req.method == "OPTIONS" -> Triple(204, "text/plain", ByteArray(0))
                req.method == "GET" && (req.path == "/" || req.path == "/index.html") -> {
                    val html = try { context.assets.open("web/index.html").readBytes() } catch (_: Exception) { webUiFallback().toByteArray(StandardCharsets.UTF_8) }
                    Triple(200, "text/html; charset=utf-8", html)
                }
                req.method == "GET" && req.path == "/docs" -> Triple(200, "text/html; charset=utf-8", docsHtml().toByteArray(StandardCharsets.UTF_8))
                req.method == "GET" && req.path == "/health" -> json(200, healthJson())
                req.method == "GET" && req.path == "/v1/models" -> json(200, modelsJson())
                req.method == "GET" && req.path == "/v1/voices" -> json(200, voicesJson())
                req.method == "GET" && req.path == "/voices" -> json(200, voicesJson())
                req.method == "POST" && (req.path == "/v1/audio/speech" || req.path == "/tts" || req.path == "/api/speak" || req.path == "/api/tts" || req.path == "/synthesize") -> {
                    speech(req)
                }
                req.method == "GET" && req.path.startsWith("/api/voices") -> json(200, voicesArrayJson())
                else -> json(404, JSONObject().put("error", "not found: ${req.method} ${req.path}").toString())
            }
        } catch (e: SynthPipeline.SynthError.NoModel) {
            json(503, JSONObject().put("error", "no model installed").toString())
        } catch (e: Exception) {
            Log.e(TAG, "route error", e)
            SilaLog.e(TAG, "route error: ${req.method} ${req.path}", e)
            json(500, JSONObject().put("error", e.message ?: "error").toString())
        }
    }

    private fun speech(req: Request): Triple<Int, String, ByteArray> {
        val body = JSONObject(String(req.body, StandardCharsets.UTF_8))
        val text = body.optString("input").ifBlank { body.optString("text") }
        if (text.isBlank()) return json(400, JSONObject().put("error", "missing input/text").toString())
        if (text.length > 20000) return json(413, JSONObject().put("error", "text too long (max 20000 chars) — split into chunks").toString())
        val voice = body.optString("voice").ifBlank { null }
        val speed = (if (body.has("speed")) body.optDouble("speed", 1.0) else 1.0).toFloat().coerceIn(0.25f, 4f)
        val format = body.optString("response_format", "wav").lowercase()
        val oldTemp = app.settings.temperature
        val oldSeed = app.settings.seed
        try {
            if (body.has("temperature")) app.settings.temperature = body.optDouble("temperature", 0.3).toFloat()
            if (body.has("temp")) app.settings.temperature = body.optDouble("temp", 0.3).toFloat()
            if (body.has("seed")) app.settings.seed = body.optLong("seed", 0L)
            val (pcm, _) = synchronized(synthLock) {
                app.freshPipeline().synthesizeToMemory(text, voice, speed)
            }
            return when (format) {
                "pcm", "pcm_s16le", "raw" -> Triple(200, "audio/pcm", pcmToPcm16(pcm))
                else -> Triple(200, "audio/wav", WavIo.toBytes(pcm, WavIo.SAMPLE_RATE))
            }
        } finally {
            app.settings.temperature = oldTemp
            app.settings.seed = oldSeed
        }
    }

    private fun pcmToPcm16(pcm: FloatArray): ByteArray {
        val out = ByteArray(pcm.size * 2)
        for (i in pcm.indices) {
            val v = Math.round(pcm[i].coerceIn(-1f, 1f) * 32767f)
            out[2 * i] = v.toByte(); out[2 * i + 1] = (v shr 8).toByte()
        }
        return out
    }

    private fun voices(): List<EngineManagerVoice> {
        val opts = EngineManager.allVoices(context, app.settings, app.models)
        return opts.map { EngineManagerVoice(it.name, it.labelFa, it.engineId) }
    }

    private data class EngineManagerVoice(val id: String, val label: String, val engine: String)

    private fun healthJson(): String {
        val arr = JSONArray()
        voices().forEach { arr.put(it.id) }
        return JSONObject()
            .put("status", "ok")
            .put("app", "SilaTTS")
            .put("version", "1.0.0")
            .put("sample_rate", 24000)
            .put("voices", arr)
            .put("model_installed", app.models.isPhononInstalled() || app.models.isOnnxInstalled(app.settings.onnxVariant, app.settings.onnxPrecision))
            .toString()
    }

    private fun modelsJson(): String {
        val data = JSONArray()
        data.put(JSONObject().put("id", "sila-mini").put("object", "model").put("owned_by", "sila").put("language", "fa"))
        data.put(JSONObject().put("id", "sila-lite").put("object", "model").put("owned_by", "sila").put("language", "fa"))
        return JSONObject().put("object", "list").put("data", data).toString()
    }

    private fun voicesJson(): String {
        val data = JSONArray()
        for (v in voices()) {
            data.put(
                JSONObject()
                    .put("id", v.id)
                    .put("object", "voice")
                    .put("name", v.label)
                    .put("engine", v.engine)
                    .put("language", "fa")
                    .put("languages", JSONArray().put("fa"))
            )
        }
        return JSONObject().put("object", "list").put("data", data).toString()
    }

    private fun voicesArrayJson(): String {
        val arr = JSONArray()
        for (v in voices()) arr.put(v.id)
        return arr.toString()
    }

    private fun json(status: Int, body: String): Triple<Int, String, ByteArray> =
        Triple(status, "application/json; charset=utf-8", body.toByteArray(StandardCharsets.UTF_8))

    private fun writeResponse(sock: Socket, status: Int, contentType: String, body: ByteArray) {
        val reason = when (status) {
            200 -> "OK"; 204 -> "No Content"; 400 -> "Bad Request"; 404 -> "Not Found"
            500 -> "Internal Server Error"; 503 -> "Service Unavailable"; else -> "OK"
        }
        val head = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type, Authorization\r\n")
            append("Access-Control-Expose-Headers: Content-Type, Content-Length\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        sock.getOutputStream().write(head.toByteArray(StandardCharsets.US_ASCII))
        if (body.isNotEmpty()) sock.getOutputStream().write(body)
        sock.getOutputStream().flush()
    }

    private fun webUiFallback(): String = "<!doctype html><html lang=\"fa\" dir=\"rtl\"><meta charset=\"utf-8\"><title>سیلا</title><body style=\"font-family:sans-serif;padding:24px\"><h1>سیلا</h1><p>رابط وب در نسخه کامل در دسترس است. API: <code>POST /v1/audio/speech</code></p></body></html>"

    private fun docsHtml(): String {
        val vlist = voices().joinToString(", ") { "<code>${it.id}</code>" }
        return """
        <!doctype html><html lang="fa" dir="rtl"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>مستندات API سیلا</title><style>body{font-family:sans-serif;margin:24px;line-height:1.7;color:#12212B}code{background:#EEF3F3;padding:2px 6px;border-radius:6px;direction:ltr;display:inline-block}pre{background:#12212B;color:#EAF6F6;padding:14px;border-radius:12px;direction:ltr;text-align:left;overflow:auto}</style></head>
        <body><h1>API گفتار سیلا — مستندات</h1>
        <p>صداهای موجود: $vlist</p>
        <h2>ساخت گفتار (سازگار با OpenAI)</h2>
        <pre>POST /v1/audio/speech
Content-Type: application/json
{
  "model": "sila-mini",
  "input": "سلام، حال شما چطور است؟",
  "voice": "parisa",
  "speed": 1.0,
  "response_format": "wav"
}</pre>
        <h2>مسیرهای ساده</h2>
        <pre>POST /tts        {"text":"…","voice":"voice1","speed":1.0}
POST /api/speak  {"text":"…","voice":"parisa","temp":0.3,"seed":42}
GET  /health
GET  /v1/voices
GET  /v1/models</pre>
        <p>همه پاسخ‌ها هدر CORS (<code>Access-Control-Allow-Origin: *</code>) دارند و درخواست‌های OPTIONS پاسخ داده می‌شوند.</p>
        </body></html>
        """.trimIndent()
    }

    companion object { private const val TAG = "SilaServer" }

    // kept for binary compat in docs: unused File import guard
    @Suppress("unused") private val unusedFileRef: Class<File> = File::class.java
}
