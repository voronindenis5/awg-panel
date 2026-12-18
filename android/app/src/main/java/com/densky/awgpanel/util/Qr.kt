package com.densky.awgpanel.util

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.densky.awgpanel.R
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter

private const val MARGIN = 2

/**
 * The QR code of a text as modules, `MARGIN` modules of quiet zone included.
 *
 * @throws com.google.zxing.WriterException when the text does not fit into a code; a client
 * config is about 350 bytes and fits with room to spare.
 */
fun qrMatrix(text: String): BitMatrix = QRCodeWriter().encode(
    text,
    BarcodeFormat.QR_CODE,
    0,
    0,
    mapOf(EncodeHintType.MARGIN to MARGIN, EncodeHintType.CHARACTER_SET to "UTF-8"),
)

/** The code as a black-on-white bitmap no larger than [sizePx]. Every module is a whole number of pixels, so scaling adds no grey seams. */
fun qrBitmap(text: String, sizePx: Int): Bitmap {
    val matrix = qrMatrix(text)
    val module = (sizePx / matrix.width).coerceAtLeast(1)
    val side = module * matrix.height
    val pixels = IntArray(side * side)
    for (y in 0 until side) {
        for (x in 0 until side) {
            pixels[y * side + x] = if (matrix.get(x / module, y / module)) Color.BLACK else Color.WHITE
        }
    }
    return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
}

/**
 * The QR code of a client config, drawn on the phone from the text. It needs nothing from the
 * panel (whose own `/qr/` needs `qrencode` on the server) and works offline.
 */
@Composable
fun QrCode(text: String, modifier: Modifier = Modifier) {
    val sizePx = with(LocalDensity.current) { 320.dp.roundToPx() }
    val bitmap = remember(text, sizePx) { runCatching { qrBitmap(text, sizePx) }.getOrNull() }
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = stringResource(R.string.config_qr_cd),
            modifier = modifier.clip(MaterialTheme.shapes.extraLarge),
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.None,
        )
    } else {
        Text(
            text = stringResource(R.string.config_qr_too_large),
            color = ComposeColor.White,
            modifier = modifier.padding(16.dp),
        )
    }
}
