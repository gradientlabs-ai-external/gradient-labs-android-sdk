package com.gradientlabs.chatsdk.internal

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.webkit.WebChromeClient.FileChooserParams
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

/** Declared in the SDK manifest under its own class so it never clashes with a host app's FileProvider. */
internal class GradientChatFileProvider : FileProvider()

/**
 * Builds the intent behind the widget's attach button: the system file picker,
 * plus a "take a photo" option when the widget accepts images and a camera app
 * is available.
 */
internal class AttachmentPicker(
    private val context: Context,
) {
    private var pendingPhoto: File? = null
    private var pendingPhotoUri: Uri? = null

    fun createIntent(params: FileChooserParams): Intent {
        val pickIntent = params.createIntent()
        // createIntent() doesn't carry the multi-select flag, so an
        // <input multiple> would only ever return one file without this.
        if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) {
            pickIntent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        clearPendingPhoto()
        val captureIntent = if (acceptsImages(params.acceptTypes)) photoCaptureIntent() else null
        if (captureIntent == null) return pickIntent
        return Intent.createChooser(pickIntent, null).apply {
            putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(captureIntent))
        }
    }

    fun parseResult(
        resultCode: Int,
        data: Intent?,
    ): Array<Uri>? {
        val photo = pendingPhoto
        val photoUri = pendingPhotoUri
        pendingPhoto = null
        pendingPhotoUri = null
        if (resultCode != Activity.RESULT_OK) {
            photo?.delete()
            return null
        }
        // The camera writes to the file we handed it and usually returns no data.
        if (photo != null && photoUri != null && photo.length() > 0) return arrayOf(photoUri)
        photo?.delete()
        // FileChooserParams.parseResult returns null for a multi-selection on
        // some Android versions even when the ClipData holds the URIs, so read
        // them directly: ClipData for multiple, getData() for a single file.
        val clip = data?.clipData
        val single = data?.data
        return when {
            clip != null -> Array(clip.itemCount) { clip.getItemAt(it).uri }
            single != null -> arrayOf(single)
            else -> null
        }
    }

    fun clearPendingPhoto() {
        pendingPhoto?.delete()
        pendingPhoto = null
        pendingPhotoUri = null
    }

    private fun photoCaptureIntent(): Intent? {
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        if (intent.resolveActivity(context.packageManager) == null) return null
        // A host app that declares CAMERA but hasn't been granted it can't
        // start the camera app at all, so leave the option out.
        if (hostDeclaresCamera() &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        var photo: File? = null
        val uri =
            try {
                photo = newPhotoFile()
                FileProvider.getUriForFile(context, authority(context), photo)
            } catch (e: Exception) {
                // IOException or SecurityException from the file, or
                // IllegalArgumentException when the host's manifest dropped our provider.
                Log.w(TAG, "Camera option unavailable; showing the file picker only.", e)
                photo?.delete()
                return null
            }
        pendingPhoto = photo
        pendingPhotoUri = uri
        return intent.apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            // The grant only reaches the camera app through ClipData when it is
            // started from inside the chooser.
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun newPhotoFile(): File {
        val dir = File(context.cacheDir, PHOTO_DIR)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Couldn't create $dir")
        // A photo can still be waiting in the composer, so only sweep old ones.
        val cutoff = System.currentTimeMillis() - PHOTO_MAX_AGE_MS
        dir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        return File.createTempFile("photo-", ".jpg", dir)
    }

    private fun hostDeclaresCamera(): Boolean {
        val info =
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.getPackageInfo(
                        context.packageName,
                        PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
                }
            } catch (_: PackageManager.NameNotFoundException) {
                return false
            }
        return info.requestedPermissions?.contains(Manifest.permission.CAMERA) == true
    }

    internal companion object {
        private const val TAG = "GradientChat"
        private const val PHOTO_DIR = "gradient_chat_photos"
        private const val PHOTO_MAX_AGE_MS = 24 * 60 * 60 * 1000L

        fun authority(context: Context) = "${context.packageName}.gradientchat.fileprovider"

        /** An empty accept list means any file, so images included. */
        fun acceptsImages(acceptTypes: Array<String>?): Boolean {
            val types = acceptTypes?.flatMap { it.split(',') }?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }
            if (types.isNullOrEmpty()) return true
            return types.any { it == "*/*" || it.startsWith("image/") || it in IMAGE_EXTENSIONS }
        }

        private val IMAGE_EXTENSIONS = setOf(".jpg", ".jpeg", ".png", ".webp", ".heic", ".heif")
    }
}
