package com.linexcam.app

import android.content.Context
import android.net.Uri
import androidx.media3.common.Effects
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.Contrast
import androidx.media3.effect.RgbAdjustment
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** GPU-based export effects for Steady and Cinematic recording. */
@OptIn(UnstableApi::class)
internal object VideoPostProcessor {
    private var activeTransformer: Transformer? = null

    fun process(
        context: Context,
        source: File,
        destination: File,
        gyroTrace: GyroMotionTrace?,
        applySteady: Boolean,
        applyCinematicGrade: Boolean,
        onComplete: (Boolean) -> Unit
    ) {
        if (destination.exists()) destination.delete()
        val videoEffects = mutableListOf<androidx.media3.common.Effect>()

        if (applySteady && gyroTrace?.hasUsableData == true) {
            videoEffects += MatrixTransformation { presentationTimeUs ->
                gyroTrace.matrixAt(presentationTimeUs)
            }
        }

        if (applyCinematicGrade) {
            videoEffects += RgbAdjustment.Builder()
                .setRedScale(1.055f)
                .setGreenScale(1.005f)
                .setBlueScale(0.945f)
                .build()
            videoEffects += Contrast(0.12f)
        }

        if (videoEffects.isEmpty()) {
            onComplete(false)
            return
        }

        val editedItem = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(source)))
            .setEffects(Effects(emptyList(), videoEffects))
            .build()

        val completed = AtomicBoolean(false)
        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                if (completed.compareAndSet(false, true)) {
                    activeTransformer = null
                    onComplete(destination.exists() && destination.length() > 0L)
                }
            }

            override fun onError(
                composition: Composition,
                exportResult: ExportResult,
                exportException: ExportException
            ) {
                destination.delete()
                if (completed.compareAndSet(false, true)) {
                    activeTransformer = null
                    onComplete(false)
                }
            }
        }

        try {
            activeTransformer = Transformer.Builder(context)
                .addListener(listener)
                .build()
            activeTransformer?.start(editedItem, destination.absolutePath)
        } catch (_: Exception) {
            destination.delete()
            if (completed.compareAndSet(false, true)) {
                activeTransformer = null
                onComplete(false)
            }
        }
    }
}
