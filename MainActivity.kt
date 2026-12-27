package com.mouxcam.ai

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.camera.view.video.AudioConfig
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val cam by lazy { LifecycleCameraController(this) }
    private val main get() = ContextCompat.getMainExecutor(this)
    private var ext: ExtensionsManager? = null
    private var ready by mutableStateOf(false)
    private var front by mutableStateOf(false)
    private var video by mutableStateOf(false)
    private var mode by mutableIntStateOf(ExtensionMode.NONE)
    private var rec by mutableStateOf<Recording?>(null)
    private var paused by mutableStateOf(false)
    private var secs by mutableLongStateOf(0L)
    private var timer by mutableIntStateOf(0)
    private var count by mutableIntStateOf(0)
    private var last: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFFFC107))) { App() } }
    }

    private fun selector() = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA

    private fun start() {
        cam.setEnabledUseCases(CameraController.IMAGE_CAPTURE)
        cam.bindToLifecycle(this)
        val provider = ProcessCameraProvider.getInstance(this)
        provider.addListener({
            val e = ExtensionsManager.getInstanceAsync(this, provider.get())
            e.addListener({ ext = e.get(); ready = true }, main)
        }, main)
    }

    private fun rebind() {
        val base = selector()
        val e = ext
        if (video || e == null || !e.isExtensionAvailable(base, mode)) mode = ExtensionMode.NONE
        cam.setEnabledUseCases(if (video) CameraController.VIDEO_CAPTURE else CameraController.IMAGE_CAPTURE)
        cam.cameraSelector = if (mode == ExtensionMode.NONE || e == null) base else e.getExtensionEnabledCameraSelector(base, mode)
    }

    private fun toast(t: String) { Toast.makeText(this, t, Toast.LENGTH_SHORT).show() }

    private fun meta(mime: String, dir: String) = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "MOUX_${System.currentTimeMillis()}")
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/MouxCam")
    }

    private fun shutter() {
        if (!ready) return
        if (!video) {
            if (count == 0) { if (timer > 0) count = timer else photo() }
            return
        }
        val current = rec
        if (current != null) current.stop() else record()
    }

    private fun photo() {
        val out = ImageCapture.OutputFileOptions.Builder(contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, meta("image/jpeg", "Pictures")).build()
        cam.takePicture(out, main, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) { last = outputFileResults.savedUri; toast("تم حفظ الصورة") }
            override fun onError(exception: ImageCaptureException) { toast("تعذر التصوير: ${exception.message}") }
        })
    }

    @SuppressLint("MissingPermission")
    private fun record() {
        val out = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(meta("video/mp4", "Movies")).build()
        secs = 0L
        paused = false
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        rec = cam.startRecording(out, AudioConfig.create(mic), main) { event ->
            if (event is VideoRecordEvent.Status) secs = event.recordingStats.recordedDurationNanos / 1_000_000_000
            if (event is VideoRecordEvent.Finalize) {
                rec = null
                if (event.hasError()) toast("خطأ في التسجيل: ${event.error}")
                else { last = event.outputResults.outputUri; toast("تم حفظ الفيديو") }
            }
        }
    }

    private fun gallery() {
        val uri = last
        if (uri == null) toast("التقط صورة أولاً")
        else startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (event?.repeatCount == 0) shutter()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    @Composable
    private fun App() {
        val need = listOfNotNull(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO,
            if (Build.VERSION.SDK_INT < 29) Manifest.permission.WRITE_EXTERNAL_STORAGE else null).toTypedArray()
        fun has() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        var ok by remember { mutableStateOf(has()) }
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { ok = has() }
        LaunchedEffect(Unit) { ask.launch(need) }
        LaunchedEffect(ok) { if (ok) start() }
        LaunchedEffect(count) { if (count > 0) { delay(1000); count -= 1; if (count == 0) photo() } }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (ok) Screen() else Button(onClick = { ask.launch(need) }, modifier = Modifier.align(Alignment.Center)) { Text("اسمح باستعمال الكاميرا") }
        }
    }

    @Composable
    private fun Chip(text: String, on: Boolean = false, click: () -> Unit) {
        TextButton(onClick = click) { Text(text, color = if (on) MaterialTheme.colorScheme.primary else Color.White) }
    }

    @Composable
    private fun BoxScope.Screen() {
        var grid by remember { mutableStateOf(false) }
        var flash by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_OFF) }
        var torch by remember { mutableStateOf(false) }
        var ev by remember { mutableFloatStateOf(0f) }
        var stab by remember { mutableStateOf(false) }
        var quality by remember { mutableStateOf("") }
        val info = if (ready) cam.cameraInfo else null
        val canStab = video && info != null && Camera2CameraInfo.from(info)
            .getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.contains(1) == true

        AndroidView(factory = { PreviewView(it).apply { controller = cam; scaleType = PreviewView.ScaleType.FIT_CENTER } }, modifier = Modifier.fillMaxSize())
        if (grid) Canvas(Modifier.fillMaxSize()) {
            for (i in 1..2) {
                val x = size.width * i / 3
                val y = size.height * i / 3
                drawLine(Color.White.copy(alpha = 0.4f), Offset(x, 0f), Offset(x, size.height))
                drawLine(Color.White.copy(alpha = 0.4f), Offset(0f, y), Offset(size.width, y))
            }
        }
        Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color(0x99000000)).statusBarsPadding().horizontalScroll(rememberScrollState())) {
            if (info?.hasFlashUnit() == true) {
                Chip("⚡ " + listOf("تلقائي", "مفعل", "مغلق")[flash]) { flash = (flash + 1) % 3; cam.imageCaptureFlashMode = flash }
                Chip("🔦", torch) { torch = !torch; cam.enableTorch(torch) }
            }
            Chip("⏱ ${timer}s") { timer = when (timer) { 0 -> 3; 3 -> 5; 5 -> 10; else -> 0 } }
            Chip("▦", grid) { grid = !grid }
            if (canStab) Chip("تثبيت", stab) {
                stab = !stab
                cam.cameraControl?.let {
                    Camera2CameraControl.from(it).setCaptureRequestOptions(CaptureRequestOptions.Builder()
                        .setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, if (stab) 1 else 0).build())
                }
            }
        }
        if (count > 0) Text("$count", modifier = Modifier.align(Alignment.Center), color = Color.White, fontSize = 96.sp)
        if (rec != null) Text("● %02d:%02d".format(secs / 60, secs % 60), modifier = Modifier.align(Alignment.Center), color = Color.Red, fontSize = 24.sp)

        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0x99000000)).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                listOf(1f, 2f, 4f).forEach { z -> Chip("${z.toInt()}x") { cam.setZoomRatio(z) } }
                if (rec == null && !video) listOf(ExtensionMode.NONE to "عادي", ExtensionMode.NIGHT to "ليلي", ExtensionMode.HDR to "HDR", ExtensionMode.BOKEH to "بورتريه")
                    .filter { it.first == ExtensionMode.NONE || ext?.isExtensionAvailable(selector(), it.first) == true }
                    .forEach { (m, name) -> Chip(name, mode == m) { mode = m; rebind() } }
                if (rec == null && video && info != null) Recorder.getVideoCapabilities(info).getSupportedQualities(DynamicRange.SDR).forEach { q ->
                    val name = when (q) { Quality.UHD -> "4K"; Quality.FHD -> "1080p"; Quality.HD -> "720p"; else -> "480p" }
                    Chip(name, quality == name) { quality = name; cam.videoCaptureQualitySelector = QualitySelector.from(q) }
                }
            }
            val range = info?.exposureState?.exposureCompensationRange
            if (range != null && range.lower < range.upper) Slider(value = ev, onValueChange = { ev = it; cam.cameraControl?.setExposureCompensationIndex(it.toInt()) },
                valueRange = range.lower.toFloat()..range.upper.toFloat(), modifier = Modifier.padding(horizontal = 40.dp))
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                Chip("المعرض") { gallery() }
                Box(Modifier.size(76.dp).clip(CircleShape).background(if (video) Color.Red else Color.White).clickable { shutter() }, Alignment.Center) {
                    if (rec != null) Text("■", color = Color.White, fontSize = 30.sp)
                }
                Chip("🔄") { if (rec == null) { front = !front; torch = false; stab = false; ev = 0f; rebind() } }
            }
            Row {
                val current = rec
                if (current == null) {
                    Chip("صورة", !video) { video = false; rebind() }
                    Chip("فيديو", video) { video = true; rebind() }
                } else Chip(if (paused) "استئناف" else "إيقاف مؤقت") {
                    if (paused) current.resume() else current.pause()
                    paused = !paused
                }
            }
        }
    }
}
