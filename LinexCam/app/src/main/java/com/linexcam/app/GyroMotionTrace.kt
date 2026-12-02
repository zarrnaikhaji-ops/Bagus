package com.linexcam.app

import android.graphics.Matrix
import kotlin.math.abs

internal data class GyroSample(
    val timestampNs: Long,
    val x: Float,
    val y: Float,
    val z: Float
)

/**
 * A low-pass camera-motion estimate derived from the phone gyroscope.
 * This is a post-recording correction, not a replacement for optical-flow or
 * hardware stabilization. It mainly corrects rotational shake and small pans.
 */
internal class GyroMotionTrace(samples: List<GyroSample>, recordingStartNs: Long) {
    private val timeUs: LongArray
    private val xAngle: DoubleArray
    private val yAngle: DoubleArray
    private val zAngle: DoubleArray
    private val xPrefix: DoubleArray
    private val yPrefix: DoubleArray
    private val zPrefix: DoubleArray

    val hasUsableData: Boolean

    init {
        val ordered = samples
            .asSequence()
            .filter { it.timestampNs >= recordingStartNs - 250_000_000L }
            .sortedBy { it.timestampNs }
            .toList()

        timeUs = LongArray(ordered.size) { (ordered[it].timestampNs - recordingStartNs) / 1_000L }
        xAngle = DoubleArray(ordered.size)
        yAngle = DoubleArray(ordered.size)
        zAngle = DoubleArray(ordered.size)

        for (i in 1 until ordered.size) {
            val dt = ((ordered[i].timestampNs - ordered[i - 1].timestampNs) / 1_000_000_000.0)
                .coerceIn(0.0, 0.05)
            xAngle[i] = xAngle[i - 1] + (ordered[i - 1].x + ordered[i].x) * 0.5 * dt
            yAngle[i] = yAngle[i - 1] + (ordered[i - 1].y + ordered[i].y) * 0.5 * dt
            zAngle[i] = zAngle[i - 1] + (ordered[i - 1].z + ordered[i].z) * 0.5 * dt
        }

        xPrefix = prefix(xAngle)
        yPrefix = prefix(yAngle)
        zPrefix = prefix(zAngle)
        hasUsableData = ordered.size >= 8 && ordered.lastOrNull()?.timestampNs?.minus(ordered.firstOrNull()?.timestampNs ?: 0L)?.let { it > 100_000_000L } == true
    }

    private fun prefix(values: DoubleArray): DoubleArray = DoubleArray(values.size + 1).also { out ->
        for (i in values.indices) out[i + 1] = out[i] + values[i]
    }

    private fun interpolate(values: DoubleArray, t: Long): Double {
        if (values.isEmpty()) return 0.0
        if (t <= timeUs.first()) return values.first()
        if (t >= timeUs.last()) return values.last()
        val right = lowerBound(timeUs, t)
        val left = (right - 1).coerceAtLeast(0)
        val span = (timeUs[right] - timeUs[left]).coerceAtLeast(1L)
        val fraction = ((t - timeUs[left]).toDouble() / span).coerceIn(0.0, 1.0)
        return values[left] + (values[right] - values[left]) * fraction
    }

    private fun average(values: DoubleArray, prefix: DoubleArray, t: Long): Double {
        if (values.isEmpty()) return 0.0
        val halfWindowUs = 220_000L
        val left = lowerBound(timeUs, t - halfWindowUs)
        val right = upperBound(timeUs, t + halfWindowUs).coerceAtLeast(left + 1)
        return (prefix[right] - prefix[left]) / (right - left).toDouble()
    }

    fun matrixAt(presentationTimeUs: Long): Matrix {
        if (!hasUsableData) return Matrix()
        val t = presentationTimeUs.coerceAtLeast(0L)
        val rollCorrection = (interpolate(zAngle, t) - average(zAngle, zPrefix, t))
            .coerceIn(-0.10, 0.10)
        val panCorrectionX = (interpolate(yAngle, t) - average(yAngle, yPrefix, t))
        val panCorrectionY = (interpolate(xAngle, t) - average(xAngle, xPrefix, t))

        // Media3 MatrixTransformation works in normalized device coordinates (-1..1).
        // A modest crop prevents black borders during frame rotation/translation.
        val scale = 1.10f
        val rotateDegrees = Math.toDegrees(rollCorrection).toFloat().coerceIn(-5f, 5f)
        val translateX = (panCorrectionX * 1.55).toFloat().coerceIn(-0.12f, 0.12f)
        val translateY = (panCorrectionY * 1.55).toFloat().coerceIn(-0.12f, 0.12f)

        return Matrix().apply {
            postScale(scale, scale)
            postRotate(rotateDegrees)
            postTranslate(translateX, translateY)
        }
    }

    private fun lowerBound(values: LongArray, target: Long): Int {
        var low = 0
        var high = values.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (values[mid] < target) low = mid + 1 else high = mid
        }
        return low.coerceIn(0, values.size - 1)
    }

    private fun upperBound(values: LongArray, target: Long): Int {
        var low = 0
        var high = values.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (values[mid] <= target) low = mid + 1 else high = mid
        }
        return low.coerceIn(1, values.size)
    }
}
