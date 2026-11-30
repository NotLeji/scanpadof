package com.leji.scanpadof.engine

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import com.leji.scanpadof.R
import com.leji.scanpadof.data.DocumentHelpers
import java.io.File
import java.io.FileOutputStream

enum class ImageExportFormat(
    val label: String,
    val ext: String,
    val mimeType: String,
    val compressFormat: Bitmap.CompressFormat,
    val quality: Int,
) {
    PNG("PNG", "png", "image/png", Bitmap.CompressFormat.PNG, 100),
    JPG("JPG", "jpg", "image/jpeg", Bitmap.CompressFormat.JPEG, 92),
    WEBP("WEBP", "webp", "image/webp", Bitmap.CompressFormat.WEBP_LOSSY, 92),
}

object ShareHelper {
    fun sharePdf(context: Context, pdfPath: String, title: String): Result<Unit> = runCatching {
        val file = File(pdfPath)
        require(pdfPath.isNotBlank() && file.exists()) { "PDF file not ready yet." }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "$title.pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        launchChooser(context, intent, context.getString(R.string.chooser_share_pdf)).getOrThrow()
    }

    fun prepareImageShareIntent(
        context: Context,
        imagePaths: List<String>,
        baseTitle: String,
        format: ImageExportFormat,
    ): Result<Intent> = runCatching {
        require(imagePaths.isNotEmpty()) { "No pages available to export." }
        val exportDir = File(context.cacheDir, "exports").apply {
            if (exists()) listFiles()?.forEach { it.delete() } else mkdirs()
        }
        val safeBase = DocumentHelpers.sanitizeFileName(baseTitle)
        val uris = ArrayList<Uri>(imagePaths.size)

        imagePaths.forEachIndexed { idx, path ->
            val src = File(path)
            val bmp = BitmapLoader.decodeOriented(src, maxLongEdge = 2600, config = Bitmap.Config.ARGB_8888)
                ?: error("Unable to read page ${idx + 1} image.")
            val suffix = if (imagePaths.size == 1) "" else "_p${idx + 1}"
            val outFile = File(exportDir, "${safeBase}${suffix}.${format.ext}")
            try {
                FileOutputStream(outFile).use { out ->
                    bmp.compress(format.compressFormat, format.quality, out)
                }
            } finally {
                bmp.recycle()
            }
            uris += FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
        }

        if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = format.mimeType
                putExtra(Intent.EXTRA_STREAM, uris.first())
                putExtra(Intent.EXTRA_SUBJECT, "$safeBase.${format.ext}")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = format.mimeType
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                putExtra(Intent.EXTRA_SUBJECT, "$safeBase (${uris.size} ${format.label})")
                clipData = ClipData.newUri(context.contentResolver, format.label, uris.first()).apply {
                    for (i in 1 until uris.size) addItem(ClipData.Item(uris[i]))
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    fun launchChooser(context: Context, intent: Intent, chooserTitle: String): Result<Unit> = runCatching {
        val chooser = Intent.createChooser(intent, chooserTitle)
        if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(chooser)
        } catch (_: ActivityNotFoundException) {
            error("No compatible app found to share.")
        }
    }

    fun prepareLogShareIntent(context: Context, logText: String, fileName: String): Result<Intent> = runCatching {
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val outFile = File(exportDir, fileName)
        outFile.writeText(logText)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
