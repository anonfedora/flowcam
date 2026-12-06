package app.flowcam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.flowcam.ui.theme.FlowCamType
import kotlinx.coroutines.delay

/** Near-black screen while streaming, to save power/heat. Double-tap wakes. Matches Stealth.dc.html. */
@Composable
fun StealthScreen(linkLabel: String, onWake: () -> Unit) {
    var elapsedSec by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { delay(1000); elapsedSec++ } }

    Surface(
        Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onDoubleTap = { onWake() }) },
        color = Color.Black,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).background(Color(0xFF7A2E31), CircleShape))
                    Text(
                        "LIVE · $linkLabel",
                        color = Color(0xFF7A828C),
                        fontSize = 13.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        letterSpacing = 0.6.sp,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                Text(
                    formatElapsed(elapsedSec),
                    color = Color(0xFF5E6670),
                    fontSize = 44.sp,
                    letterSpacing = 1.sp,
                    fontFamily = FlowCamType.Mono,
                    modifier = Modifier.padding(top = 14.dp),
                )
                Text(
                    "Screen dimmed to save battery and heat",
                    color = Color(0xFF7A828C),
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 14.dp),
                )
            }
        }
        Box(Modifier.fillMaxSize().padding(bottom = 48.dp), contentAlignment = Alignment.BottomCenter) {
            Row(
                Modifier
                    .background(Color.Transparent, RoundedCornerShape(999.dp))
                    .padding(20.dp, 0.dp)
                    .padding(vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Lock, contentDescription = null, tint = Color(0xFF8A929C), modifier = Modifier.size(16.dp))
                Text("Tap twice to wake", color = Color(0xFF8A929C), fontSize = 14.sp, modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

private fun formatElapsed(totalSec: Long): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return "%02d:%02d:%02d".format(h, m, s)
}
