package com.leji.scanpadof.engine

import org.json.JSONArray
import org.json.JSONObject

enum class ScanFilter(val label: String) {
    MAGIC_COLOR("Magic Color"),
    CRISP_BW("Crisp B&W"),
    GRAYSCALE("Grayscale"),
    ORIGINAL("Original"),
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

    fun toJson(): String = JSONObject().apply {
        put(
            "pts",
            JSONArray().apply {
                put(tlX.toDouble()); put(tlY.toDouble())
                put(trX.toDouble()); put(trY.toDouble())
                put(brX.toDouble()); put(brY.toDouble())
                put(blX.toDouble()); put(blY.toDouble())
            },
        )
    }.toString()

    companion object {
        val FULL = NormalizedQuad(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
        val DEFAULT_INSET = NormalizedQuad(0.06f, 0.06f, 0.94f, 0.06f, 0.94f, 0.94f, 0.06f, 0.94f)

        fun fromJson(json: String): NormalizedQuad? {
            if (json.isBlank()) return null
            return runCatching {
                val arr = JSONObject(json).getJSONArray("pts")
                if (arr.length() != 8) return null
                NormalizedQuad(
                    tlX = arr.getDouble(0).toFloat(),
                    tlY = arr.getDouble(1).toFloat(),
                    trX = arr.getDouble(2).toFloat(),
                    trY = arr.getDouble(3).toFloat(),
                    brX = arr.getDouble(4).toFloat(),
                    brY = arr.getDouble(5).toFloat(),
                    blX = arr.getDouble(6).toFloat(),
                    blY = arr.getDouble(7).toFloat(),
                ).clamped()
            }.getOrNull()
        }
    }
}
