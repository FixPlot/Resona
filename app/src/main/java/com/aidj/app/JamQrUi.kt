package com.aidj.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.media.ImageReader
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean

object JamQrCodec {
    fun encode(hostAddress: String, pin: String): String {
        val clean = hostAddress.trim()
        val ip = clean.substringBefore(':')
        val port = clean.substringAfter(':', "").toIntOrNull() ?: PhoneConnectManager.PHONE_HTTP_PORT
        return buildString {
            append("resona://jam?ip=").append(URLEncoder.encode(ip, "UTF-8"))
            append("&port=").append(port)
            if (pin.isNotBlank()) append("&pin=").append(URLEncoder.encode(pin.trim(), "UTF-8"))
        }
    }

    fun decode(raw: String): Pair<String, String>? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        if (s.startsWith("resona://jam", ignoreCase = true)) {
            val u = runCatching { Uri.parse(s) }.getOrNull() ?: return null
            val ip = u.getQueryParameter("ip")?.trim().orEmpty()
            if (ip.isEmpty()) return null
            val port = u.getQueryParameter("port")?.toIntOrNull() ?: PhoneConnectManager.PHONE_HTTP_PORT
            val pin = u.getQueryParameter("pin")?.trim().orEmpty()
            return "$ip:$port" to pin
        }
        val parts = s.split('|')
        val addr = JamManager.normalizeJamAddr(parts[0])
        if (addr.count { it == '.' } >= 3) {
            return addr to (parts.getOrNull(1)?.trim().orEmpty())
        }
        return null
    }

    fun generateQrBitmap(text: String, sizePx: Int = 640): Bitmap? = runCatching {
        val hints = mapOf(EncodeHintType.MARGIN to 1)
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val w = matrix.width
        val h = matrix.height
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                pixels[rowOff + x] = if (matrix.get(x, y)) AndroidColor.BLACK else AndroidColor.WHITE
            }
        }
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, w, 0, 0, w, h)
        }
    }.getOrNull()
}

@Composable
fun JamQrShowDialog(
    hostAddress: String,
    pin: String,
    hostName: String,
    accent: Color,
    onDismiss: () -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    LaunchedEffect(Unit) { JamManager.refreshHostIp() }
    val payload = remember(hostAddress, pin) { JamQrCodec.encode(hostAddress, pin) }
    val qrState by produceState<Pair<Boolean, ImageBitmap?>>(false to null, payload) {
        value = false to null
        val bmp = withContext(Dispatchers.Default) { JamQrCodec.generateQrBitmap(payload, 640)?.asImageBitmap() }
        value = true to bmp
    }
    val qrDone = qrState.first
    val qrImg = qrState.second

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(rc.dialogBg)
                .border(0.8.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                if (en) "Join Resona Jam" else "Подключение к Jam",
                color = rc.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold
            )
            Text(
                hostName.ifBlank { "Resona Host" },
                color = accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold
            )
            Box(
                modifier = Modifier
                    .size(232.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White)
                    .padding(12.dp),
                contentAlignment = Alignment.Center
            ) {
                when {
                    qrImg != null -> Image(qrImg, "Jam QR", modifier = Modifier.fillMaxSize())
                    !qrDone -> CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.5.dp, color = accent)
                    else -> Text("QR Error", color = Color.Black, fontSize = 13.sp)
                }
            }
            Text(
                buildString {
                    append(hostAddress)
                    if (pin.isNotBlank()) append("  ·  PIN: $pin")
                },
                color = rc.ink.copy(alpha = 0.78f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center
            )
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = accent),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(42.dp)
            ) {
                Text(if (en) "Done" else "Готово", color = onAccentColor(accent), fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun JamQrScannerDialog(
    accent: Color,
    onScanned: (address: String, pin: String) -> Unit,
    onDismiss: () -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    var hasCamera by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCamera = granted
    }
    LaunchedEffect(Unit) {
        if (!hasCamera) permLauncher.launch(Manifest.permission.CAMERA)
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(rc.dialogBg)
                .border(0.8.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                if (en) "Scan Jam QR Code" else "Сканировать QR-код Jam",
                color = rc.ink, fontSize = 17.sp, fontWeight = FontWeight.Bold
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(270.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                if (hasCamera) {
                    Camera2QrPreview(
                        onDecoded = { raw ->
                            val parsed = JamQrCodec.decode(raw)
                            if (parsed != null) onScanned(parsed.first, parsed.second)
                        }
                    )
                    Box(
                        modifier = Modifier
                            .size(185.dp)
                            .border(2.dp, accent, RoundedCornerShape(16.dp))
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Text(
                            if (en) "Camera permission is required to scan QR codes"
                            else "Нужен доступ к камере для сканирования QR-кода",
                            color = rc.ink.copy(alpha = 0.78f),
                            fontSize = 12.5.sp,
                            textAlign = TextAlign.Center
                        )
                        Button(
                            onClick = { permLauncher.launch(Manifest.permission.CAMERA) },
                            colors = ButtonDefaults.buttonColors(containerColor = accent)
                        ) {
                            Text(if (en) "Allow Camera" else "Разрешить камеру", color = onAccentColor(accent), fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            OutlinedButton(
                onClick = onDismiss,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(42.dp)
            ) {
                Text(if (en) "Cancel" else "Отмена", color = rc.ink, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun Camera2QrPreview(onDecoded: (String) -> Unit) {
    val ctx = LocalContext.current
    val curOnDecoded by rememberUpdatedState(onDecoded)
    val doneFlag = remember { AtomicBoolean(false) }

    val holder = remember {
        object {
            val lock = Any()
            @Volatile var closed: Boolean = false
            var camera: CameraDevice? = null
            var session: CameraCaptureSession? = null
            var previewSurface: Surface? = null
            var reader: ImageReader? = null
            var thread: HandlerThread? = null
            var handler: Handler? = null
            var lastDecodeMs: Long = 0L

            fun close() = synchronized(lock) {
                closed = true
                runCatching { session?.close() }; session = null
                runCatching { camera?.close() }; camera = null
                runCatching { previewSurface?.release() }; previewSurface = null
                runCatching { reader?.close() }; reader = null
                runCatching { thread?.quitSafely() }; thread = null; handler = null
            }
        }
    }

    val zxingReader = remember {
        MultiFormatReader().apply {
            setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
        }
    }

    DisposableEffect(Unit) {
        onDispose { holder.close() }
    }

    AndroidView(
        factory = { c ->
            TextureView(c).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        if (holder.closed) return
                        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
                        val camId = runCatching {
                            cm.cameraIdList.firstOrNull { id ->
                                cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                            } ?: cm.cameraIdList.firstOrNull()
                        }.getOrNull() ?: return

                        val capSize = runCatching {
                            val map = cm.getCameraCharacteristics(camId)
                                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                            map?.getOutputSizes(ImageFormat.YUV_420_888)
                                ?.filter { it.width in 320..1280 && it.height in 240..960 }
                                ?.minByOrNull { kotlin.math.abs(it.width * it.height - 640 * 480) }
                        }.getOrNull() ?: android.util.Size(640, 480)

                        val ht = HandlerThread("ResonaQrCam").apply { start() }
                        val hd = Handler(ht.looper)
                        val ir = ImageReader.newInstance(capSize.width, capSize.height, ImageFormat.YUV_420_888, 2)
                        st.setDefaultBufferSize(capSize.width, capSize.height)
                        val previewSurface = Surface(st)

                        synchronized(holder.lock) {
                            if (holder.closed) {
                                runCatching { previewSurface.release() }
                                runCatching { ir.close() }
                                runCatching { ht.quitSafely() }
                                return
                            }
                            holder.thread = ht
                            holder.handler = hd
                            holder.reader = ir
                            holder.previewSurface = previewSurface
                        }

                        ir.setOnImageAvailableListener({ r ->
                            var yBytes: ByteArray? = null
                            var imgW = 0
                            var imgH = 0
                            synchronized(holder.lock) {
                                if (holder.closed || holder.reader !== r) return@setOnImageAvailableListener
                                val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                                try {
                                    val now = System.currentTimeMillis()
                                    if (doneFlag.get() || now - holder.lastDecodeMs < 180L) return@setOnImageAvailableListener
                                    holder.lastDecodeMs = now
                                    val plane = img.planes[0]
                                    val buf = plane.buffer
                                    val iw = img.width
                                    val ih = img.height
                                    val rs = plane.rowStride
                                    val ps = plane.pixelStride.coerceAtLeast(1)
                                    val rem = buf.remaining()
                                    if (iw <= 0 || ih <= 0 || rs <= 0 || rem <= 0) return@setOnImageAvailableListener
                                    val packed = ByteArray(iw * ih)
                                    if (ps == 1 && rs == iw && rem >= iw * ih) {
                                        buf.get(packed, 0, iw * ih)
                                    } else {
                                        val basePos = buf.position()
                                        val rowTmp = ByteArray(rs.coerceAtLeast(iw))
                                        for (row in 0 until ih) {
                                            val rowOff = row * rs
                                            if (rowOff >= rem) break
                                            val toRead = minOf(rs, rem - rowOff)
                                            buf.position(basePos + rowOff)
                                            buf.get(rowTmp, 0, toRead)
                                            val dstOff = row * iw
                                            if (ps == 1) {
                                                System.arraycopy(rowTmp, 0, packed, dstOff, minOf(iw, toRead))
                                            } else {
                                                var col = 0
                                                while (col < iw && col * ps < toRead) {
                                                    packed[dstOff + col] = rowTmp[col * ps]
                                                    col++
                                                }
                                            }
                                        }
                                    }
                                    yBytes = packed; imgW = iw; imgH = ih
                                } finally {
                                    runCatching { img.close() }
                                }
                            }
                            val data = yBytes ?: return@setOnImageAvailableListener
                            val text = runCatching {
                                val src = PlanarYUVLuminanceSource(data, imgW, imgH, 0, 0, imgW, imgH, false)
                                zxingReader.decodeWithState(BinaryBitmap(HybridBinarizer(src))).text
                            }.getOrNull()
                            zxingReader.reset()
                            if (!text.isNullOrBlank() && JamQrCodec.decode(text) != null && doneFlag.compareAndSet(false, true)) {
                                android.os.Handler(android.os.Looper.getMainLooper()).post { curOnDecoded(text) }
                            }
                        }, hd)

                        runCatching {
                            cm.openCamera(camId, object : CameraDevice.StateCallback() {
                                override fun onOpened(dev: CameraDevice) {
                                    synchronized(holder.lock) {
                                        val pSurf = holder.previewSurface
                                        val rSurf = holder.reader?.surface
                                        val hdl = holder.handler
                                        if (holder.closed || pSurf == null || rSurf == null || hdl == null || !pSurf.isValid || !rSurf.isValid) {
                                            runCatching { dev.close() }
                                            return
                                        }
                                        holder.camera = dev
                                        runCatching {
                                            val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                                addTarget(pSurf)
                                                addTarget(rSurf)
                                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                            }
                                            @Suppress("DEPRECATION")
                                            dev.createCaptureSession(
                                                listOf(pSurf, rSurf),
                                                object : CameraCaptureSession.StateCallback() {
                                                    override fun onConfigured(s: CameraCaptureSession) {
                                                        synchronized(holder.lock) {
                                                            if (holder.closed) {
                                                                runCatching { s.close() }
                                                                return
                                                            }
                                                            holder.session = s
                                                            runCatching { s.setRepeatingRequest(req.build(), null, hdl) }
                                                        }
                                                    }
                                                    override fun onConfigureFailed(s: CameraCaptureSession) {}
                                                },
                                                hdl
                                            )
                                        }.onFailure {
                                            holder.camera = null
                                            runCatching { dev.close() }
                                        }
                                    }
                                }
                                override fun onDisconnected(dev: CameraDevice) {
                                    synchronized(holder.lock) { if (holder.camera === dev) holder.camera = null }
                                    runCatching { dev.close() }
                                }
                                override fun onError(dev: CameraDevice, error: Int) {
                                    synchronized(holder.lock) { if (holder.camera === dev) holder.camera = null }
                                    runCatching { dev.close() }
                                }
                            }, hd)
                        }.onFailure {
                            holder.close()
                        }
                    }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        holder.close()
                        return true
                    }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
            }
        },
        modifier = Modifier.fillMaxSize()
    )
}
