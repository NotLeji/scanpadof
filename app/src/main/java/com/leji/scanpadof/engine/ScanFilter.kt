package com.leji.scanpadof.engine

import androidx.annotation.StringRes
import com.leji.scanpadof.R
import java.util.Locale

enum class ScanFilter(@param:StringRes val labelRes: Int) {
    MAGIC_COLOR(R.string.filter_magic_color),
    CRISP_BW(R.string.filter_crisp_bw),
    GRAYSCALE(R.string.filter_grayscale),
    ORIGINAL(R.string.filter_original),
    ;

    companion object {
        fun fromName(name: String): ScanFilter =
            entries.firstOrNull { it.name == name } ?: MAGIC_COLOR
    }
}

/** Normalized 0..1 document corner coordinates in clockwise order: TL, TR, BR, BL. */
data class NormalizedQuad(
    val tlX: Float,
    val tlY: Float,
    val trX: Float,
    val trY: Float,
    val brX: Float,
    val brY: Float,
    val blX: Float,
    val blY: Float,
) {
    fun clamped(): NormalizedQuad = NormalizedQuad(
        tlX = tlX.coerceIn(0f, 1f),
        tlY = tlY.coerceIn(0f, 1f),
        trX = trX.coerceIn(0f, 1f),
        trY = trY.coerceIn(0f, 1f),
        brX = brX.coerceIn(0f, 1f),
        brY = brY.coerceIn(0f, 1f),
        blX = blX.coerceIn(0f, 1f),
        blY = blY.coerceIn(0f, 1f),
    )

    fun isFullFrame(epsilon: Float = 0.005f): Boolean =
        tlX <= epsilon && tlY <= epsilon &&
            trX >= 1f - epsilon && trY <= epsilon &&
            brX >= 1f - epsilon && brY >= 1f - epsilon &&
            blX <= epsilon && blY >= 1f - epsilon

    fun toPointsArray(width: Float, height: Float): FloatArray = floatArrayOf(
        tlX * width, tlY * height,
        trX * width, trY * height,
        brX * width, brY * height,
        blX * width, blY * height,
    )

    fun toJson(): String = String.format(
        Locale.US,
        "{\"pts\":[%.5f,%.5f,%.5f,%.5f,%.5f,%.5f,%.5f,%.5f]}",
        tlX, tlY, trX, trY, brX, brY, blX, blY,
    )

    companion object {
        private val floatRegex = Regex("[-+]?[0-9]*\\.?[0-9]+(?:[eE][-+]?[0-9]+)?")
        val FULL = NormalizedQuad(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
        val DEFAULT_INSET = NormalizedQuad(0.06f, 0.06f, 0.94f, 0.06f, 0.94f, 0.94f, 0.06f, 0.94f)

        fun fromJson(json: String): NormalizedQuad? {
            if (json.isBlank()) return null
            val nums = floatRegex.findAll(json).mapNotNull { it.value.toFloatOrNull() }.toList()
            if (nums.size != 8) return null
            return NormalizedQuad(
                tlX = nums[0],
                tlY = nums[1],
                trX = nums[2],
                trY = nums[3],
                brX = nums[4],
                brY = nums[5],
                blX = nums[6],
                blY = nums[7],
            ).clamped()
        }
    }
}
