package com.github.danieladams456.morsebook.app

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import morsebook.v1.CoverArt

// An absent slot keeps the original text inset, including for damaged thumbnails.
@Composable
internal fun coverThumbnail(art: CoverArt): (@Composable () -> Unit)? {
    val encoded = art.thumbnailWebp
    if (encoded.isEmpty) return null
    val bitmap = remember(encoded) {
        val bytes = encoded.toByteArray()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outMimeType == "image/webp" && bounds.outWidth == 48 && bounds.outHeight == 72) {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        } else null
    } ?: return null
    return { Image(bitmap, contentDescription = null, modifier = Modifier.size(32.dp, 48.dp).testTag("cover-thumbnail")) }
}
