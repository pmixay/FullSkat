package com.fullskat.phone.camera

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** This phone's photo settings (not synced: a watch has no gallery). */
class PhotoPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("photos", Context.MODE_PRIVATE)
    private val _saveToGallery = MutableStateFlow(prefs.getBoolean(KEY_SAVE, true))

    /** Photos taken in the app are also kept in the gallery, under Pictures/FullSkat. On unless turned off. */
    val saveToGallery: StateFlow<Boolean> = _saveToGallery.asStateFlow()

    fun setSaveToGallery(on: Boolean) {
        prefs.edit().putBoolean(KEY_SAVE, on).apply()
        _saveToGallery.value = on
    }

    private val _instantSend = MutableStateFlow(prefs.getBoolean(KEY_INSTANT, false))

    /** The camera's "send at once" mode: the shutter takes one photo and sends it with the typed text. */
    val instantSend: StateFlow<Boolean> = _instantSend.asStateFlow()

    fun setInstantSend(on: Boolean) {
        prefs.edit().putBoolean(KEY_INSTANT, on).apply()
        _instantSend.value = on
    }

    private companion object {
        const val KEY_SAVE = "save_to_gallery"
        const val KEY_INSTANT = "instant_send"
    }
}

/** Copies photos into the shared gallery through MediaStore (no storage permission from Android 10 on). */
object Gallery {
    private const val TAG = "Gallery"
    private val folder = "${Environment.DIRECTORY_PICTURES}/FullSkat"

    /** Copies the JPEG at [source] into Pictures/FullSkat; false when it could not. Call off the main thread. */
    fun saveJpeg(context: Context, source: Uri, name: String = "FullSkat_${System.currentTimeMillis()}.jpg"): Boolean {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, folder)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val target = runCatching { resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) }
            .getOrNull() ?: return false
        return try {
            resolver.openInputStream(source).use { input ->
                resolver.openOutputStream(target).use { output ->
                    requireNotNull(input).copyTo(requireNotNull(output))
                }
            }
            resolver.update(target, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            true
        } catch (e: Exception) {
            Log.w(TAG, "could not save a photo to the gallery", e)
            runCatching { resolver.delete(target, null, null) }
            false
        }
    }
}
