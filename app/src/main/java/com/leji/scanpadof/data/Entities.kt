package com.leji.scanpadof.data

import androidx.annotation.StringRes
import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Fts4
import androidx.room3.FtsOptions
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.leji.scanpadof.R
import com.leji.scanpadof.engine.ScanFilter

enum class PdfQualityPreset(
    @param:StringRes val labelRes: Int,
    val dpiLabel: String,
    val maxLongEdgePx: Int,
    val jpegQuality: Int,
) {
    EMAIL(R.string.preset_email, "150 DPI", 1200, 60),
    STANDARD(R.string.preset_standard, "200 DPI", 1800, 82),
    PRINT(R.string.preset_print, "300 DPI", 2600, 92),
}

enum class SortOrder(@param:StringRes val labelRes: Int) {
    RECENT(R.string.sort_recent),
    NAME(R.string.sort_name),
}

@Entity(tableName = "folders")
data class FolderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "documents",
    foreignKeys = [
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["folder_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [Index("folder_id"), Index("updated_at")],
)
data class DocumentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    @ColumnInfo(name = "folder_id") val folderId: Long? = null,
    @ColumnInfo(name = "pdf_path") val pdfPath: String = "",
    @ColumnInfo(name = "thumbnail_path") val thumbnailPath: String = "",
    @ColumnInfo(name = "page_count") val pageCount: Int = 0,
    @ColumnInfo(name = "file_size_bytes") val fileSizeBytes: Long = 0,
    @ColumnInfo(name = "quality_preset") val qualityPreset: String = PdfQualityPreset.STANDARD.name,
    @ColumnInfo(name = "searchable_pdf") val searchablePdf: Boolean = true,
    @ColumnInfo(name = "ocr_text") val ocrText: String = "",
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at") val updatedAt: Long = System.currentTimeMillis(),
) {
    fun preset(): PdfQualityPreset =
        PdfQualityPreset.entries.firstOrNull { it.name == qualityPreset } ?: PdfQualityPreset.STANDARD
}

@Fts4(contentEntity = DocumentEntity::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "documents_fts")
data class DocumentFtsEntity(
    val title: String,
    @ColumnInfo(name = "ocr_text") val ocrText: String,
)

@Entity(
    tableName = "pages",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["document_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("document_id")],
)
data class PageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "document_id") val documentId: Long,
    val position: Int,
    @ColumnInfo(name = "image_path") val imagePath: String,
    @ColumnInfo(name = "raw_image_path") val rawImagePath: String = "",
    @ColumnInfo(name = "crop_quad_json") val cropQuadJson: String = "",
    @ColumnInfo(name = "filter_mode") val filterMode: String = ScanFilter.MAGIC_COLOR.name,
    @ColumnInfo(name = "rotation_degrees") val rotationDegrees: Int = 0,
    @ColumnInfo(name = "ocr_text") val ocrText: String = "",
    @ColumnInfo(name = "ocr_lines_json") val ocrLinesJson: String = "",
) {
    fun filter(): ScanFilter = ScanFilter.fromName(filterMode)
    fun effectiveRawPath(): String = rawImagePath.ifBlank { imagePath }
}
