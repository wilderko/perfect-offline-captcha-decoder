package app.captchadecoder

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.captchadecoder.engine.DownloadCenter
import app.captchadecoder.engine.DownloadProgress
import app.captchadecoder.engine.ModelDownloadService
import app.captchadecoder.engine.ModelRegistry
import app.captchadecoder.engine.ModelStore
import app.captchadecoder.engine.PpOcrEngine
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
    val confidence: Double? = null,
    val actionsJson: String? = null,
    val error: String? = null,
    val busy: Boolean = false,
    val serverUrl: String? = null,
)

class CaptchaDecoderViewModel(application: Application) : AndroidViewModel(application) {
    val store = ModelStore(application)
    private val engine = PpOcrEngine(store)
    private val server = LocalApiServer(application, store, engine)
    private val _state = MutableStateFlow(UiState())
    val state = _state.asStateFlow()

    init {
        if (store.isInstalled()) {
            DownloadCenter.state.value = DownloadProgress(
                "ready",
                ModelRegistry.androidModel.totalBytes,
                ModelRegistry.androidModel.totalBytes,
            )
            _state.value = _state.value.copy(modelInstalled = true, download = DownloadCenter.state.value)
        } else {
            ensureModelDownload()
        }
        try {
            val port = server.start()
            _state.value = _state.value.copy(serverUrl = "http://127.0.0.1:$port")
        } catch (_: Exception) {}
        viewModelScope.launch {
            DownloadCenter.state.collect { p ->
                val installed = store.isInstalled()
                _state.value = _state.value.copy(modelInstalled = installed, download = p)
            }
        }
    }

    fun ensureModelDownload() {
        if (store.isInstalled()) return
        ModelDownloadService.start(getApplication())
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
                _state.value = _state.value.copy(image = bitmap, resultText = null, confidence = null, actionsJson = null, error = null)
                if (store.isInstalled()) decodeImage()
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = e.message ?: "Could not read image")
            }
        }
    }

    fun setImage(bitmap: Bitmap?) {
        _state.value = _state.value.copy(image = bitmap, resultText = null, confidence = null, actionsJson = null, error = null)
    }

    fun decodeImage() {
        val bitmap = _state.value.image ?: run {
            _state.value = _state.value.copy(error = "Choose a CAPTCHA image first")
            return
        }
        if (!store.isInstalled()) {
            _state.value = _state.value.copy(error = "Model is still downloading — please wait for 100%")
            ensureModelDownload()
            return
        }
        if (_state.value.busy) return
        _state.value = _state.value.copy(busy = true, error = null, resultText = null, actionsJson = null)
        viewModelScope.launch {
            try {
                val res = withContext(Dispatchers.Default) { engine.recognize(bitmap, store.readCharset()) }
                val answer = JSONObject()
                    .put("action", "type")
                    .put("text", res.text)
                    .put("checks", JSONObject().put("confidence", res.confidence))
                _state.value = _state.value.copy(
                    busy = false,
                    resultText = res.text.ifBlank { "(no text recognised)" },
                    confidence = res.confidence,
                    actionsJson = answer.toString(),
                )
            } catch (e: Exception) {
                _state.value = _state.value.copy(busy = false, error = e.message ?: "Decode failed")
            }
        }
    }

    override fun onCleared() {
        server.stop()
        engine.close()
        super.onCleared()
    }
}
