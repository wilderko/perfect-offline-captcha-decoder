package app.captchadecoder

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.captchadecoder.engine.ModelRegistry

private val AppColors = darkColorScheme(
    primary = Color(0xFF22C55E),
    onPrimary = Color(0xFF03110A),
    background = Color(0xFF0B0F14),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF111821),
    onSurface = Color(0xFFE6EDF3),
    surfaceVariant = Color(0xFF16202B),
    onSurfaceVariant = Color(0xFFB8C2CC),
    outline = Color(0xFF263242),
    error = Color(0xFFEF4444),
)

class MainActivity : ComponentActivity() {
    private val viewModel: CaptchaDecoderViewModel by viewModels()
    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        viewModel.handleUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            MaterialTheme(colorScheme = AppColors) {
                val state by viewModel.state.collectAsState()
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    DecoderScreen(
                        state = state,
                        onPick = { pickImage.launch("image/*") },
                        onDecode = { viewModel.decodeImage() },
                        onDownload = { viewModel.ensureModelDownload() },
                        onCopy = { copyResult(state.resultText ?: state.actionsJson) },
                        onTextMode = { viewModel.setTextMode(it) },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND) {
            val uri: Uri? = if (android.os.Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (uri != null) viewModel.handleUri(uri)
        }
    }

    private fun copyResult(text: String?) {
        if (text.isNullOrBlank()) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Captcha Decoder", text))
    }
}

@Composable
private fun DecoderScreen(
    state: UiState,
    onPick: () -> Unit,
    onDecode: () -> Unit,
    onDownload: () -> Unit,
    onCopy: () -> Unit,
    onTextMode: (Boolean) -> Unit,
) {
    val cardColor = MaterialTheme.colorScheme.surface
    val border = MaterialTheme.colorScheme.outline
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(Color(0xFF16202B), RoundedCornerShape(12.dp))
                    .border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.size(12.dp))
            Column {
                Text("Captcha Decoder", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("100% offline · local model · zero cloud traffic", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = cardColor), border = androidx.compose.foundation.BorderStroke(1.dp, border)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("On-device model", fontWeight = FontWeight.Bold)
                    Text(
                        if (state.modelInstalled) "Ready" else when (state.download.status) {
                            "downloading" -> "Downloading ${state.download.percent.toInt()}%"
                            "verifying" -> "Verifying…"
                            "error" -> "Error"
                            else -> "Not downloaded"
                        },
                        color = if (state.modelInstalled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(ModelRegistry.krakenV12.title, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                Text(
                    "Hugging Face: ${ModelRegistry.krakenV12.sourceUrl.removePrefix("https://huggingface.co/")} · ${ModelRegistry.krakenV12.license} · ${"%.2f".format(ModelRegistry.krakenV12.downloadGb)} GB",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.5.sp,
                )
                Text(
                    "Best public CaptchaKraken model (Midnight V2 4B Q4): clicks, grids, drags, sliders, hold & animated challenges.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.5.sp,
                )
                if (!state.modelInstalled) {
                    LinearProgressIndicator(
                        progress = { (state.download.percent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(7.dp),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (state.download.status == "error") {
                        Text(state.download.error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = onDownload, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(if (state.download.status == "downloading") "Downloading automatically…" else "Download model now")
                    }
                }
                if (state.serverUrl != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Browser API: ${state.serverUrl}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = cardColor), border = androidx.compose.foundation.BorderStroke(1.dp, border)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Decode a CAPTCHA", fontWeight = FontWeight.Bold)
                val image = state.image
                if (image != null) {
                    Image(
                        bitmap = image.asImageBitmap(),
                        contentDescription = "Selected CAPTCHA",
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp)
                            .background(Color(0xFF0B0F14), RoundedCornerShape(10.dp))
                            .border(1.dp, border, RoundedCornerShape(10.dp))
                            .padding(8.dp),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(120.dp)
                            .background(Color(0xFF0B0F14), RoundedCornerShape(10.dp))
                            .border(1.dp, border, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Pick, paste or share a CAPTCHA image", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onPick, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Filled.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text("Choose image")
                    }
                    Button(
                        onClick = onDecode,
                        enabled = !state.busy && image != null,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(if (state.busy) "Decoding…" else "Decode")
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Text CAPTCHA (distorted letters)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("Off = puzzle/screenshot (clicks, grids, drags, sliders)", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                    }
                    Switch(checked = state.textMode, onCheckedChange = onTextMode)
                }
                Text("Tip: you can also share any screenshot or image to Captcha Decoder.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.5.sp)
            }
        }

        if (state.error != null) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF2A1215)), border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.error)) {
                Text(state.error, modifier = Modifier.padding(14.dp), color = Color(0xFFFCA5A5), fontSize = 13.sp)
            }
        }

        if (state.resultText != null || state.resultSummary != null) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF0E1F16)), border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (state.engine?.startsWith("captchakraken") == true) "CaptchaKraken result" else "Recognised CAPTCHA",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                    )
                    if (state.resultText != null) {
                        Text(
                            state.resultText,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 2.sp,
                        )
                    }
                    state.resultSummary?.let {
                        Text(it, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    state.confidence?.let {
                        Text("Confidence ${"%.1f".format(it * 100)}%", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    }
                    state.actionsJson?.let { json ->
                        Text(
                            json,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(onClick = onCopy) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text("Copy result")
                    }
                }
            }
        }

        Text(
            "The model is downloaded once from Hugging Face after installation and then runs entirely on this device. No image ever leaves your phone.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.5.sp,
        )
    }
}
