package local.ieltsstudio.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.awaitCancellation
import local.ieltsstudio.app.AppGraph
import local.ieltsstudio.app.ui.SyncViewModel.Phase
import local.ieltsstudio.app.ui.SyncViewModel.Step
import local.ieltsstudio.core.Days
import local.ieltsstudio.core.Epoch
import local.ieltsstudio.core.sync.QrDecoder
import local.ieltsstudio.core.sync.SyncException
import local.ieltsstudio.core.sync.SyncTarget
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.coroutines.cancellation.CancellationException

/** Pair with the Mac's 「手机同步」 page and merge the two sets of records. */
@Composable
fun SyncScreen(vm: SyncViewModel, graph: AppGraph, close: () -> Unit) {
    val phase = vm.phase
    val working = phase is Phase.Working
    // Leaving mid-sync could leave the Mac merged and the phone not; wait for the answer.
    BackHandler { if (!working) close() }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = close, enabled = !working) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
            Text("与 Mac 同步", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        }
        HorizontalDivider()
        when (phase) {
            Phase.Ready -> Pairing(vm, graph)
            is Phase.Working -> Progress(phase, vm.macName)
            is Phase.Done -> Finished(phase.outcome, graph, vm, close)
            is Phase.Failed -> Failure(phase, vm)
        }
    }
}

@Composable
private fun Pairing(vm: SyncViewModel, graph: AppGraph) {
    val context = LocalContext.current
    val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    LaunchedEffect(hasCamera) { if (!hasCamera) vm.manual = true }
    val manual = vm.manual
    var scanNote by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(selected = !manual, onClick = { vm.manual = false }, shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text("扫码") }
            SegmentedButton(selected = manual, onClick = { vm.manual = true }, shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text("手动输入") }
        }
        if (manual) {
            ManualEntry(vm)
        } else {
            ScanPanel(hasCamera, scanNote) { text ->
                try {
                    val target = SyncTarget.parse(text)
                    if (target != null) vm.start(target) else scanNote = "这不是 Mac 版「手机同步」页上的二维码。"
                } catch (e: SyncException) {
                    scanNote = e.message
                }
            }
        }
        SectionCard {
            Text("怎么同步", style = MaterialTheme.typography.titleMedium)
            Text("1. 在 Mac 版左侧栏打开「手机同步」，点「开始配对」。")
            Text("2. 用这一页扫描 Mac 上的二维码。扫不了就选「手动输入」，填 Mac 上显示的地址和配对码。")
            Text(
                "两台设备要连着同一个 Wi-Fi。同步会合并两边的背词记录，手机上没背完的这一轮会保留。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ManualEntry(vm: SyncViewModel) {
    var error by remember { mutableStateOf<String?>(null) }
    val focus = LocalFocusManager.current
    fun submit() {
        try {
            val target = SyncTarget.manual(vm.address, vm.code)
            focus.clearFocus()
            vm.start(target)
        } catch (e: SyncException) {
            error = e.message
        }
    }
    OutlinedTextField(
        value = vm.address, onValueChange = { vm.address = it; error = null },
        label = { Text("地址") }, placeholder = { Text("192.168.1.23:52580") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = vm.code, onValueChange = { value -> vm.code = value.filter(Char::isDigit).take(6); error = null },
        label = { Text("配对码") }, placeholder = { Text("6 位数字") }, singleLine = true,
        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, letterSpacing = 4.sp),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { submit() }),
        modifier = Modifier.fillMaxWidth(),
    )
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
    Button(onClick = ::submit, enabled = vm.address.isNotBlank() && vm.code.length == 6, modifier = Modifier.fillMaxWidth()) {
        Text("开始同步")
    }
}

@Composable
private fun ScanPanel(hasCamera: Boolean, note: String?, onText: (String) -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var granted by remember { mutableStateOf(cameraGranted(context)) }
    var asked by rememberSaveable { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        asked = true
    }
    // Permission may be granted in system settings while the app is away.
    LifecycleResumeEffect(Unit) {
        granted = cameraGranted(context)
        onPauseOrDispose { }
    }
    LaunchedEffect(Unit) { if (hasCamera && !granted && !asked) request.launch(Manifest.permission.CAMERA) }

    Box(
        Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(24.dp)).background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        when {
            !hasCamera -> Text("这台设备没有相机，请用「手动输入」。", color = Color.White, modifier = Modifier.padding(24.dp))
            cameraError != null -> Text(cameraError!!, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
            granted -> {
                CameraScanner(onText = onText, onError = { cameraError = it })
                Viewfinder()
            }
            else -> Column(
                Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("扫码需要使用相机", color = Color.White, style = MaterialTheme.typography.titleMedium)
                Text("也可以改用「手动输入」。", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodyMedium)
                Button(onClick = {
                    // After a refusal with "don't ask again", only system settings can grant it.
                    val blocked = asked && activity != null && !activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
                    if (blocked) openAppSettings(context) else request.launch(Manifest.permission.CAMERA)
                }) { Text("允许使用相机") }
            }
        }
    }
    Text(
        note ?: "把 Mac 上的二维码放进框里，会自动识别。",
        color = if (note != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun Viewfinder() {
    Canvas(Modifier.fillMaxSize(0.72f)) {
        drawRoundRect(
            color = Color.White.copy(alpha = 0.9f),
            cornerRadius = CornerRadius(20.dp.toPx()), style = Stroke(width = 3.dp.toPx()),
        )
    }
}

/** Back camera preview, with every frame's luminance handed to ZXing. */
@Composable
private fun CameraScanner(onText: (String) -> Unit, onError: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val latest by rememberUpdatedState(onText)
    val preview = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize())
    LaunchedEffect(owner) {
        val executor = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(context)
        val shown = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder().setResolutionStrategy(
                    ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                ).build()
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        val decoder = QrDecoder()
        var last: String? = null
        var lastAt = 0L
        analysis.setAnalyzer(executor) { image ->
            image.use {
                val plane = it.planes[0]
                val buffer = plane.buffer
                val bytes = ByteArray(buffer.remaining()).also { array -> buffer.get(array) }
                val text = decoder.decode(bytes, plane.rowStride, it.width, it.height) ?: return@use
                val time = SystemClock.elapsedRealtime()
                // The same code shows up in frame after frame.
                if (text == last && time - lastAt < 2000) return@use
                last = text
                lastAt = time
                main.execute { latest(text) }
            }
        }
        var provider: ProcessCameraProvider? = null
        try {
            provider = ProcessCameraProvider.awaitInstance(context)
            provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, shown, analysis)
            awaitCancellation()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError("打不开相机，请改用「手动输入」。")
        } finally {
            provider?.unbind(shown, analysis)
            analysis.clearAnalyzer()
            executor.shutdown()
        }
    }
}

@Composable
private fun Progress(phase: Phase.Working, mac: String?) {
    Column(
        Modifier.fillMaxSize().padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(mac?.let { "正在和 $it 同步" } ?: "正在同步", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Step.entries.forEach { step ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                        when {
                            step < phase.step -> Icon(Icons.Filled.CheckCircle, contentDescription = "完成", tint = Palette.correct)
                            step == phase.step -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            else -> Icon(Icons.Outlined.Circle, contentDescription = null, tint = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        step.label,
                        color = if (step > phase.step) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        fontWeight = if (step == phase.step) FontWeight.Medium else FontWeight.Normal,
                    )
                }
            }
        }
        val progress = phase.progress
        if (phase.step == Step.Upload && progress != null) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(0.7f))
        }
        Text(
            "请停留在这一页，同步完成前不要关闭 Wi-Fi。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Finished(outcome: SyncViewModel.Outcome, graph: AppGraph, vm: SyncViewModel, close: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = Palette.correct, modifier = Modifier.size(52.dp))
        Text("已和 ${outcome.mac} 同步", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        SectionCard {
            Exchange("手机 → Mac", SyncViewModel.describe(outcome.sent))
            Exchange("Mac → 手机", SyncViewModel.describe(outcome.received))
            Text(
                "两边现在是同一份背词记录。之前的记录在 Mac 和手机上各留了一份备份。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        outcome.examAdopted?.let {
            SectionCard {
                Text("考试日期", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (outcome.examReplaced) "考试日期已改为 Mac 上的 ${examText(it)}。"
                    else "手机上原来没有考试日期，已改用 Mac 上的 ${examText(it)}。"
                )
            }
        }
        outcome.macExam?.let { mac ->
            SectionCard {
                Text("两边的考试日期不同", style = MaterialTheme.typography.titleMedium)
                Text("手机：${graph.settings.examDate?.let(::examText) ?: "未设置"}\nMac：${examText(mac)}")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = vm::useMacExamDate) { Text("用 Mac 的日期") }
                    TextButton(onClick = vm::keepPhoneExamDate) { Text("保留手机的") }
                }
            }
        }
        Button(onClick = close, modifier = Modifier.fillMaxWidth()) { Text("完成") }
    }
}

@Composable
private fun Exchange(label: String, text: String) {
    Row {
        Text(
            label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(96.dp).alignByBaseline(),
        )
        Text(text, modifier = Modifier.weight(1f).alignByBaseline())
    }
}

@Composable
private fun Failure(failed: Phase.Failed, vm: SyncViewModel) {
    Column(
        Modifier.fillMaxSize().padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(48.dp))
        Text("没有同步", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text(failed.message, textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (failed.retryable) {
                Button(onClick = vm::retry) { Text("重试") }
                OutlinedButton(onClick = vm::edit) { Text(if (vm.manual) "修改地址" else "重新扫码") }
            } else {
                Button(onClick = vm::edit) { Text(if (vm.manual) "重新输入配对码" else "重新扫码") }
            }
        }
    }
}

private fun examText(day: Epoch): String =
    Days.date(day).format(DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.CHINA))

private fun cameraGranted(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

private fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
