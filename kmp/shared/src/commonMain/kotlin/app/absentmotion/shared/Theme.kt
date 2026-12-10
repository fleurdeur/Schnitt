package app.absentmotion.shared

import androidx.compose.runtime.Composable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color

// Schnitt's palette, shared across Android and iOS. Phase 1: theme + shell
// only; the Android app keeps rendering from shared/ until each screen is
// ported here and verified (see docs/KMP.md).
object SchnittTheme {
    val Green = Color(0xFF59D98C)
    val Ink = Color(0xFF0A120C)
}

@Composable
fun SchnittSharedLabel(text: String) {
    MaterialTheme {
        Text(text, color = SchnittTheme.Green)
    }
}
