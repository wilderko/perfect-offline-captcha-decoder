package app.captchadecoder

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.captchadecoder.engine.CaptchaEngineRouter
import app.captchadecoder.engine.DownloadCenter
import app.captchadecoder.engine.DownloadProgress
import app.captchadecoder.engine.ModelDownloadService
import app.captchadecoder.engine.ModelRegistry
import app.captchadecoder.engine.ModelStore
import app.captchadecoder.net.LocalApiServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class UiState(
    val modelInstalled: Boolean = false,
    val download: DownloadProgress = DownloadProgress(),
    val image: Bitmap? = null,
    val resultText: String? = null,
    val resultSummary: String? = null,
    val actionsJson: String? = null,
    val confidence: Double? = null,
    val error: String? = null,
    val busy: Boolean = false,
    val serverUrl: String? = null,
    val textMode: Boolean = false,
    val engine: String? = null,
    val fallbackInstalled: Boolean = false,
)

class CaptchaDecoderViewModel(application: Application) : AndroidViewModel(application) {
    val store = ModelStore(application)
    private val router = CaptchaEngineRouter(store, application)
    private val server = LocalApiServer(application, store, router)
    private val _state = MutableStateFlow(UiState())
    val state = _state.asStateFlow()

    init {
        val modelId = ModelRegistry.DEFAULT_MODEL_ID
        if (store.isInstalled(modelId)) {
            DownloadCenter.state.value = DownloadProgress(
                "ready",
                ModelRegistry.krakenV12.totalBytes,
                ModelRegistry.krakenV12.totalBytes,
                "",
                "",
                modelId,
            )
            _state.value = _state.value.copy(modelInstalled = true, download = DownloadCenter.state.value)
        } else {
            ensureModelDownload()
        }
        _state.value = _state.value.copy(fallbackInstalled = store.isInstalled(ModelRegistry.TEXT_MODEL_ID))
        try {
            val port = server.start()
            _state.value = _state.value.copy(serverUrl = "http://127.0.0.1:$port")
        } catch (_: Exception) {}
        viewModelScope.launch {
            DownloadCenter.state.collect { p ->
                if (p.modelId.isEmpty() || p.modelId == modelId) {
                    val installed = store.isInstalled(modelId)
                    _state.value = _state.value.copy(
                        modelInstalled = installed,
                        download = if (installed) DownloadProgress("ready", ModelRegistry.krakenV12.totalBytes, ModelRegistry.krakenV12.totalBytes, "", "", modelId) else p,
                    )
                    if (installed && p.status == "ready" && !store.isInstalled(ModelRegistry.TEXT_MODEL_ID)) {
                        ModelDownloadService.start(getApplication(), ModelRegistry.TEXT_MODEL_ID)
                    }
                } else if (p.modelId == ModelRegistry.TEXT_MODEL_ID && p.status == "ready") {
                    _state.value = _state.value.copy(fallbackInstalled = true)
                }
            }
        }
    }

    fun ensureModelDownload() {
        if (store.isInstalled(ModelRegistry.DEFAULT_MODEL_ID)) return
        ModelDownloadService.start(getApplication(), ModelRegistry.DEFAULT_MODEL_ID)
    }

    fun setTextMode(enabled: Boolean) {
        _state.value = _state.value.copy(textMode = enabled)
    }

    fun handleUri(uri: Uri?) {
        if (uri == null) return
        viewModelScope.launch {
            try {
                val bitmap = withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                        BitmapFactory.decodeStream(input)
                    }
                } ?: throw IllegalStateException("Could not read image")
                _state.value = _state.value.copy(
                    image = bitmap,
                    resultText = null,
                    resultSummary = null,
                    actionsJson = null,
                    confidence = null,
                    error = null,
                    engine = null,
                )
                if (canSolve()) decodeImage()
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = e.message ?: "Could not read image")
            }
        }
    }

    private fun canSolve(): Boolean =
        store.isInstalled(ModelRegistry.DEFAULT_MODEL_ID) || store.isInstalled(ModelRegistry.TEXT_MODEL_ID)

    fun setImage(bitmap: Bitmap?) {
        _state.value = _state.value.copy(
            image = bitmap,
            resultText = null,
            resultSummary = null,
            actionsJson = null,
            confidence = null,
            error = null,
            engine = null,
        )
    }

    fun decodeImage() {
        val bitmap = _state.value.image ?: run {
            _state.value = _state.value.copy(error = "Choose a CAPTCHA image first")
            return
        }
        if (!canSolve()) {
            _state.value = _state.value.copy(error = "CaptchaKraken Midnight V2 model is still downloading — please wait for 100%")
            ensureModelDownload()
            return
        }
        if (_state.value.busy) return
        val textMode = _state.value.textMode
        _state.value = _state.value.copy(
            busy = true,
            error = null,
            resultText = null,
            resultSummary = null,
            actionsJson = null,
            confidence = null,
        )
        viewModelScope.launch {
            try {
                val res = withContext(Dispatchers.Default) { router.solve(bitmap, textMode) }
                val answer = res.answer
                val action = answer.optString("action", "")
                if (action == "type") {
                    val text = answer.optString("text", "")
                    val conf = answer.optJSONObject("checks")?.optDouble("confidence", Double.NaN)?.takeIf { !it.isNaN() }
                    KeepAliveService.start(getApplication())
                    _state.value = _state.value.copy(
                        busy = false,
                        resultText = text.ifBlank { "(no text recognised)" },
                        resultSummary = "CaptchaKraken: typed text",
                        confidence = conf,
                        actionsJson = answer.toString(2),
                        engine = res.engine,
                    )
                } else {
                    val summary = buildString {
                        append("Action: ").append(action)
                        val pts = answer.optJSONArray("points")
                        if (pts != null && pts.length() > 0) append(" · ").append(pts.length()).append(" point(s)")
                        val drags = answer.optJSONArray("drags")
                        if (drags != null && drags.length() > 0) append(" · ").append(drags.length()).append(" drag(s)")
                        val goal = answer.optString("goal", "")
                        if (goal.isNotBlank()) append("\n").append(goal)
                    }
                    KeepAliveService.start(getApplication())
                    _state.value = _state.value.copy(
                        busy = false,
                        resultText = null,
                        resultSummary = summary,
                        actionsJson = answer.toString(2),
                        engine = res.engine,
                    )
                }
            } catch (e: Exception) {
                _state.value = _state.value.copy(busy = false, error = e.message ?: "Decode failed")
            }
        }
    }

    override fun onCleared() {
        // The loopback API and an in-flight local inference intentionally outlive
        // the Activity while KeepAliveService is foreground (browser extensions).
        super.onCleared()
    }
}
