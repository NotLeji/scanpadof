package com.leji.scanpadof.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.leji.scanpadof.R
import com.leji.scanpadof.data.PageEntity
import com.leji.scanpadof.engine.AppLogger
import com.leji.scanpadof.engine.BitmapLoader
import com.leji.scanpadof.engine.DocumentDetector
import com.leji.scanpadof.engine.ImageEnhancer
import com.leji.scanpadof.engine.NormalizedQuad
import com.leji.scanpadof.engine.PerspectiveWarp
import com.leji.scanpadof.engine.ScanFilter
import java.io.File
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CropAdjustScreen(
    page: PageEntity?,
    pageCount: Int,
    isBusy: Boolean,
    onBack: () -> Unit,
    onSave: (quad: NormalizedQuad, filter: ScanFilter, rotationDegrees: Int) -> Unit,
    onApplyFilterToAll: (ScanFilter) -> Unit,
) {
    if (page == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            LoadingIndicator(modifier = Modifier.size(36.dp))
        }
        return
    }

    val rawPath = page.effectiveRawPath()
    var rawBitmap by remember(rawPath) { mutableStateOf<Bitmap?>(null) }
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var previewMode by remember { mutableStateOf(false) }

    var quad by remember(page.id) {
        mutableStateOf(NormalizedQuad.fromJson(page.cropQuadJson) ?: NormalizedQuad.FULL)
    }
    var selectedFilter by remember(page.id) { mutableStateOf(page.filter()) }
    var rotationDegrees by remember(page.id) { mutableIntStateOf(page.rotationDegrees) }
    var activeHandle by remember { mutableIntStateOf(-1) }

    LaunchedEffect(rawPath) {
        val decoded = withContext(Dispatchers.IO) {
            AppLogger.trace("CropUI", "decodeRawPreview") {
                BitmapLoader.decodeOriented(File(rawPath), maxLongEdge = 1600, config = Bitmap.Config.ARGB_8888)
            }
        }
        rawBitmap = decoded
        if (decoded != null && page.cropQuadJson.isBlank()) {
            quad = withContext(Dispatchers.Default) {
                AppLogger.trace("CropUI", "autoDetectQuad") {
                    DocumentDetector.detectFromBitmap(decoded)
                }
            }
        }
    }

    LaunchedEffect(rawBitmap, previewMode, quad, selectedFilter, rotationDegrees) {
        val src = rawBitmap ?: return@LaunchedEffect
        if (!previewMode) return@LaunchedEffect
        previewBitmap = withContext(Dispatchers.Default) {
            AppLogger.trace("CropUI", "enhancePreview(${selectedFilter.name})") {
                val warped = PerspectiveWarp.warpAndRotate(src, quad, rotationDegrees, maxLongEdge = 1000)
                try {
                    val out = ImageEnhancer.enhanceBitmap(warped, selectedFilter)
                    if (out === src) src.copy(Bitmap.Config.ARGB_8888, false) else out
                } finally {
                    if (warped !== src) warped.recycle()
                }
            }
        }
    }

    Scaffold(
        containerColor = Color(0xFF101216),
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back), tint = Color.White)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        onClick = { previewMode = false },
                        shape = RoundedCornerShape(10.dp),
                        color = if (!previewMode) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.12f),
                    ) {
                        Text(
                            text = stringResource(R.string.crop_tab_crop),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }
                    Surface(
                        onClick = { previewMode = true },
                        shape = RoundedCornerShape(10.dp),
                        color = if (previewMode) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.12f),
                    ) {
                        Text(
                            text = stringResource(R.string.crop_tab_enhance),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }
                }
                IconButton(
                    onClick = {
                        rotationDegrees = (rotationDegrees + 90) % 360
                    },
                ) {
                    Icon(Icons.AutoMirrored.Outlined.RotateRight, contentDescription = stringResource(R.string.crop_rotate_90), tint = Color.White)
                }
            }
        },
        bottomBar = {
            Surface(color = Color(0xFF1A1D24)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(ScanFilter.entries) { filter ->
                            val active = filter == selectedFilter
                            Surface(
                                onClick = {
                                    selectedFilter = filter
                                    previewMode = true
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = if (active) MaterialTheme.colorScheme.primaryContainer else Color.White.copy(alpha = 0.08f),
                                border = BorderStroke(
                                    width = if (active) 1.5.dp else 1.dp,
                                    color = if (active) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.2f),
                                ),
                            ) {
                                Text(
                                    text = stringResource(filter.labelRes),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else Color.White,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilledTonalButton(
                            onClick = {
                                rawBitmap?.let { bmp ->
                                    quad = DocumentDetector.detectFromBitmap(bmp)
                                    previewMode = false
                                }
                            },
                            enabled = !isBusy && rawBitmap != null,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            modifier = Modifier.height(46.dp),
                        ) {
                            Icon(Icons.Outlined.CropFree, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(" ${stringResource(R.string.crop_auto)}", maxLines = 1)
                        }

                        if (pageCount > 1) {
                            TextButton(
                                onClick = { onApplyFilterToAll(selectedFilter) },
                                enabled = !isBusy,
                            ) {
                                Text(stringResource(R.string.crop_apply_all), color = Color.White)
                            }
                        }

                        Button(
                            onClick = { onSave(quad, selectedFilter, rotationDegrees) },
                            enabled = !isBusy && rawBitmap != null,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp),
                        ) {
                            Text(
                                text = stringResource(if (isBusy) R.string.crop_saving else R.string.crop_save_page),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            val src = rawBitmap
            if (src == null) {
                LoadingIndicator(modifier = Modifier.size(36.dp))
                return@BoxWithConstraints
            }

            if (previewMode) {
                val bmp = previewBitmap
                if (bmp == null) {
                    LoadingIndicator(modifier = Modifier.size(36.dp))
                } else {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = stringResource(R.string.crop_cd_enhanced),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
                val density = LocalDensity.current
                val boxW = with(density) { maxWidth.toPx() }
                val boxH = with(density) { maxHeight.toPx() }
                val scale = minOf(boxW / src.width.toFloat(), boxH / src.height.toFloat())
                val drawW = src.width * scale
                val drawH = src.height * scale
                val leftOff = (boxW - drawW) * 0.5f
                val topOff = (boxH - drawH) * 0.5f
                val primaryColor = MaterialTheme.colorScheme.primary

                Box(modifier = Modifier.fillMaxSize()) {
                    Image(
                        bitmap = src.asImageBitmap(),
                        contentDescription = stringResource(R.string.crop_cd_raw),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )

                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(src.width, src.height, boxW, boxH) {
                                detectDragGestures(
                                    onDragStart = { pos ->
                                        val pts = quad.toPointsArray(drawW, drawH)
                                        var bestIdx = -1
                                        var bestDist = 96f
                                        for (i in 0 until 4) {
                                            val hx = leftOff + pts[i * 2]
                                            val hy = topOff + pts[i * 2 + 1]
                                            val d = hypot(pos.x - hx, pos.y - hy)
                                            if (d < bestDist) {
                                                bestDist = d
                                                bestIdx = i
                                            }
                                        }
                                        activeHandle = bestIdx
                                    },
                                    onDragEnd = { activeHandle = -1 },
                                    onDragCancel = { activeHandle = -1 },
                                    onDrag = { change, _ ->
                                        if (activeHandle < 0) return@detectDragGestures
                                        change.consume()
                                        val nx = ((change.position.x - leftOff) / drawW).coerceIn(0f, 1f)
                                        val ny = ((change.position.y - topOff) / drawH).coerceIn(0f, 1f)
                                        quad = when (activeHandle) {
                                            0 -> quad.copy(tlX = nx, tlY = ny)
                                            1 -> quad.copy(trX = nx, trY = ny)
                                            2 -> quad.copy(brX = nx, brY = ny)
                                            else -> quad.copy(blX = nx, blY = ny)
                                        }
                                    },
                                )
                            },
                    ) {
                        val pts = quad.toPointsArray(drawW, drawH)
                        val corners = List(4) { i -> Offset(leftOff + pts[i * 2], topOff + pts[i * 2 + 1]) }
                        val path = Path().apply {
                            moveTo(corners[0].x, corners[0].y)
                            lineTo(corners[1].x, corners[1].y)
                            lineTo(corners[2].x, corners[2].y)
                            lineTo(corners[3].x, corners[3].y)
                            close()
                        }
                        drawPath(path, color = primaryColor.copy(alpha = 0.16f))
                        drawPath(path, color = primaryColor, style = Stroke(width = 5f))
                        corners.forEachIndexed { idx, pt ->
                            val isSelected = idx == activeHandle
                            drawCircle(
                                color = Color.White,
                                radius = if (isSelected) 24f else 18f,
                                center = pt,
                            )
                            drawCircle(
                                color = primaryColor,
                                radius = if (isSelected) 18f else 13f,
                                center = pt,
                            )
                        }
                    }

                    if (activeHandle in 0..3) {
                        val (hx, hy) = when (activeHandle) {
                            0 -> quad.tlX to quad.tlY
                            1 -> quad.trX to quad.trY
                            2 -> quad.brX to quad.brY
                            else -> quad.blX to quad.blY
                        }
                        val align = if (hx < 0.5f && hy < 0.4f) Alignment.TopEnd else Alignment.TopStart
                        LoupeOverlay(
                            bitmap = src,
                            normX = hx,
                            normY = hy,
                            accent = primaryColor,
                            modifier = Modifier
                                .align(align)
                                .padding(8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LoupeOverlay(
    bitmap: Bitmap,
    normX: Float,
    normY: Float,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val imgBmp = remember(bitmap) { bitmap.asImageBitmap() }
    Surface(
        shape = CircleShape,
        border = BorderStroke(2.5.dp, accent),
        color = Color.Black,
        modifier = modifier.size(104.dp),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape),
        ) {
            val cropSize = (minOf(bitmap.width, bitmap.height) * 0.18f).roundToInt().coerceAtLeast(32)
            val cx = (normX * bitmap.width).roundToInt()
            val cy = (normY * bitmap.height).roundToInt()
            val srcX = (cx - cropSize / 2).coerceIn(0, (bitmap.width - cropSize).coerceAtLeast(0))
            val srcY = (cy - cropSize / 2).coerceIn(0, (bitmap.height - cropSize).coerceAtLeast(0))
            val srcW = cropSize.coerceAtMost(bitmap.width - srcX)
            val srcH = cropSize.coerceAtMost(bitmap.height - srcY)
            drawImage(
                image = imgBmp,
                srcOffset = IntOffset(srcX, srcY),
                srcSize = IntSize(srcW, srcH),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
            )
            val midX = size.width * 0.5f
            val midY = size.height * 0.5f
            drawLine(accent, Offset(midX - 18f, midY), Offset(midX + 18f, midY), strokeWidth = 3f)
            drawLine(accent, Offset(midX, midY - 18f), Offset(midX, midY + 18f), strokeWidth = 3f)
        }
    }
}
