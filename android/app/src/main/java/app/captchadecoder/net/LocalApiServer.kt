package app.captchadecoder.net

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import app.captchadecoder.engine.AndroidCaptchaEngine
import app.captchadecoder.engine.DownloadCenter
import app.captchadecoder.engine.EngineNotReady
import app.captchadecoder.engine.ModelDownloadService
import app.captchadecoder.engine.ModelRegistry
import app.captchadecoder.engine.ModelStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tiny loopback HTTP API for browser extensions on Android.
 * Bound strictly to 127.0.0.1, ports 8790–8794, CORS limited to extension origins.
 */
class LocalApiServer(
    private val context: Context,
    private val store: ModelStore,
    private val engine: AndroidCaptchaEngine,
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var thread: Thread? = null
    @Volatile var port: Int = 0
        private set

    fun start(): Int {
        if (!running.compareAndSet(false, true)) return port
        val socket = try {
            var bound: ServerSocket? = null
            for (p in 8790..8794) {
                try {
                    val s = ServerSocket()
                    s.reuseAddress = true
                    s.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), p), 32)
                    bound = s
                    port = p
                    break
                } catch (_: Exception) {
                }
            }
            bound ?: throw IllegalStateException("No free loopback port 8790-8794")
        } catch (e: Exception) {
            running.set(false)
            throw e
        }
        serverSocket = socket
        thread = Thread({
            while (running.get()) {
                try {
                    val client = socket.accept()
                    Thread { handle(client) }.apply { isDaemon = true }.start()
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }, "captcha-decoder-api").apply { isDaemon = true; start() }
        return port
    }

    fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        thread?.interrupt()
        thread = null
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 30_000
                val input = BufferedInputStream(s.getInputStream())
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val path = parts[1].substringBefore("?").trimEnd('/').ifEmpty { "/" }
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
                val origin = headers["origin"]
                val corsAllowed = originAllowed(origin)
                if (method == "OPTIONS") {
                    if (!corsAllowed) return respond(s, 403, error("origin not allowed"), origin)
                    return respond(s, 204, null, origin)
                }
                if (!corsAllowed) return respond(s, 403, error("origin not allowed"), origin)
                if (method == "GET") {
                    return when (path) {
                        "/", "/api/health", "/health" -> respond(s, 200, JSONObject().put("ok", true).put("app", "Perfect Offline Captcha Decoder").put("version", "1.2.0"), origin)
                        "/api/bootstrap" -> respond(s, 200, bootstrapJson(), origin)
                        "/api/models" -> respond(s, 200, JSONObject().put("ok", true).put("model", modelJson(ModelRegistry.DEFAULT_MODEL_ID)), origin)
                        "/api/models/status" -> respond(s, 200, JSONObject().put("ok", true).put("download", downloadJson(ModelRegistry.DEFAULT_MODEL_ID)), origin)
                        else -> respond(s, 404, error("not found"), origin)
                    }
                }
                if (method == "POST") {
                    val length = headers["content-length"]?.toIntOrNull() ?: 0
                    if (length <= 0 || length > MAX_BODY) return respond(s, 413, error("invalid request body size"), origin)
                    val body = ByteArray(length)
                    var off = 0
                    while (off < length) {
                        val n = input.read(body, off, length - off)
                        if (n <= 0) break
                        off += n
                    }
                    val json = try {
                        JSONObject(String(body, 0, off, Charsets.UTF_8))
                    } catch (_: Exception) {
                        return respond(s, 400, error("invalid JSON"), origin)
                    }
                    if (path == "/api/solve") return respond(s, 200, solve(json), origin)
                    if (path == "/api/models/download") {
                        val modelId = json.optString("id", ModelRegistry.DEFAULT_MODEL_ID).ifBlank { ModelRegistry.DEFAULT_MODEL_ID }
                        try {
                            ModelRegistry.get(modelId)
                        } catch (_: Exception) {
                            return respond(s, 404, error("unknown model"), origin)
                        }
                        ModelDownloadService.start(context, modelId)
                        return respond(s, 200, JSONObject().put("ok", true).put("started", true).put("download", downloadJson(modelId)), origin)
                    }
                    return respond(s, 404, error("not found"), origin)
                }
                respond(s, 405, error("method not allowed"), origin)
            } catch (_: SocketTimeoutException) {
            } catch (_: Exception) {
                try { respond(s, 500, error("internal error"), null) } catch (_: Exception) {}
            }
        }
    }

    private fun solve(json: JSONObject): JSONObject {
        val raw = json.optString("image", "")
        if (raw.isBlank()) return error("missing base64 image")
        var b64 = raw
        if (b64.startsWith("data:")) {
            val comma = b64.indexOf(',')
            if (comma < 0) return error("invalid data URL")
            b64 = b64.substring(comma + 1)
        }
        val bytes = try {
            Base64.decode(b64, Base64.DEFAULT)
        } catch (_: Exception) {
            return error("invalid base64 image")
        }
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE) return error("image is too large")
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: return error("image cannot be decoded")
        if (bitmap.width < 8 || bitmap.height < 8) return error("image is too small")
        val textMode = json.optBoolean("text_mode", false)
        app.captchadecoder.KeepAliveService.start(context)
        val result = try {
            engine.solve(bitmap, textMode)
        } catch (e: EngineNotReady) {
            return JSONObject().put("ok", false).put("error", e.message ?: "Model is not downloaded yet").put("model_not_ready", true)
        } catch (e: Exception) {
            return error(e.message ?: "solve failed")
        }
        val usedKraken = result.engine.startsWith("captchakraken")
        val modelId = if (usedKraken) ModelRegistry.DEFAULT_MODEL_ID else ModelRegistry.TEXT_MODEL_ID
        return JSONObject()
            .put("ok", true)
            .put("app", "Perfect Offline Captcha Decoder")
            .put("model", modelId)
            .put("model_title", ModelRegistry.get(modelId).title)
            .put("engine", result.engine)
            .put("size", JSONArray().put(result.size[0]).put(result.size[1]))
            .put("answer", result.answer)
            .put("actions", result.actions)
    }

    private fun bootstrapJson(): JSONObject = JSONObject()
        .put("ok", true)
        .put("app", "Perfect Offline Captcha Decoder")
        .put("app_id", "captchadecoder")
        .put("version", "1.2.0")
        .put("port", port)
        .put("model", modelJson(ModelRegistry.DEFAULT_MODEL_ID))

    private fun modelJson(modelId: String): JSONObject {
        val spec = ModelRegistry.get(modelId)
        val models = JSONArray()
        for (m in ModelRegistry.models) {
            models.put(
                JSONObject()
                    .put("id", m.id)
                    .put("title", m.title)
                    .put("description", m.description)
                    .put("license", m.license)
                    .put("size_bytes", m.totalBytes)
                    .put("download_gb", m.downloadGb)
                    .put("installed", store.isInstalled(m.id))
                    .put("selected", m.id == modelId)
            )
        }
        return JSONObject()
            .put("id", spec.id)
            .put("title", spec.title)
            .put("installed", store.isInstalled(spec.id))
            .put("download", downloadJson(modelId))
            .put("models", models)
    }

    private fun downloadJson(modelId: String): JSONObject {
        val st = if (DownloadCenter.state.value.modelId == modelId) {
            DownloadCenter.state.value
        } else if (store.isInstalled(modelId)) {
            val total = ModelRegistry.get(modelId).totalBytes
            app.captchadecoder.engine.DownloadProgress("ready", total, total, "", "", modelId)
        } else {
            app.captchadecoder.engine.DownloadProgress("idle", 0, ModelRegistry.get(modelId).totalBytes, "", "", modelId)
        }
        return JSONObject()
            .put("model_id", modelId)
            .put("status", st.status)
            .put("downloaded", st.downloaded)
            .put("total", st.total)
            .put("percent", st.percent.toDouble())
            .put("file", st.file)
            .put("error", st.error)
    }

    private fun originAllowed(origin: String?): Boolean {
        if (origin.isNullOrBlank() || origin == "null") return true
        if (origin.startsWith("chrome-extension://") || origin.startsWith("moz-extension://")) return true
        return origin == "http://127.0.0.1" || origin == "http://localhost" ||
            origin.startsWith("http://127.0.0.1:") || origin.startsWith("http://localhost:")
    }

    private fun error(msg: String): JSONObject = JSONObject().put("ok", false).put("error", msg)

    private fun respond(socket: Socket, code: Int, body: JSONObject?, origin: String?) {
        val raw = body?.toString()?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        val out = socket.getOutputStream()
        val status = when (code) {
            200 -> "OK"; 204 -> "No Content"; 400 -> "Bad Request"; 403 -> "Forbidden"
            404 -> "Not Found"; 405 -> "Method Not Allowed"; 413 -> "Payload Too Large"; else -> "Error"
        }
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $code $status\r\n")
        sb.append("Content-Type: application/json; charset=utf-8\r\n")
        sb.append("Content-Length: ${raw.size}\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("Connection: close\r\n")
        if (origin != null && originAllowed(origin)) {
            sb.append("Access-Control-Allow-Origin: $origin\r\n")
            sb.append("Vary: Origin\r\n")
            sb.append("Access-Control-Allow-Headers: Content-Type\r\n")
            sb.append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
        }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
        if (raw.isNotEmpty()) out.write(raw)
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString(Charsets.ISO_8859_1.name())
            if (b == '\n'.code) {
                val s = buf.toString(Charsets.ISO_8859_1.name())
                return s.removeSuffix("\r")
            }
            if (buf.size() > 16 * 1024) throw IllegalStateException("header too long")
            buf.write(b)
        }
    }

    companion object {
        const val MAX_BODY = 12 * 1024 * 1024
        const val MAX_IMAGE = 10 * 1024 * 1024
    }
}
