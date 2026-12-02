package dev.xvreye.tv.ui

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.xvreye.tv.R
import dev.xvreye.tv.net.Status
import dev.xvreye.tv.net.StreamJob
import dev.xvreye.tv.t

/**
 * The decoded picture of a [StreamJob]. [cover] fills the whole screen and crops; otherwise the picture keeps its aspect (sub streams are
 * stretched to the main stream's aspect). Status messages sit on top of the picture and are large enough to read from the sofa.
 */
@Composable
fun VideoSurface(job: StreamJob, modifier: Modifier = Modifier, aspect: Float? = null, cover: Boolean = false) {
    val size = job.videoSize
    val ratio = aspect ?: job.displayAspect ?: size?.let { it.first.toFloat() / it.second }
    Box(modifier.background(Color.Black).clipToBounds(), Alignment.Center) {
        // A new StreamJob needs a new SurfaceView: the factory runs once and binds its callback to the job it was created with.
        val make: (android.content.Context) -> SurfaceView = { ctx ->
            SurfaceView(ctx).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(h: SurfaceHolder) = job.attach(h.surface)
                    override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) {}
                    override fun surfaceDestroyed(h: SurfaceHolder) = job.detach()
                })
            }
        }
        key(job, cover) {
            if (cover && ratio != null) BoxWithConstraints(Modifier.fillMaxSize().clipToBounds(), Alignment.Center) {
                val rc = maxWidth / maxHeight
                val w = if (rc > ratio) maxWidth else maxHeight * ratio
                val h = if (rc > ratio) maxWidth / ratio else maxHeight
                AndroidView(make, Modifier.requiredSize(w, h))
            } else AndroidView(make, modifier = ratio?.let { Modifier.aspectRatio(it) } ?: Modifier.fillMaxSize())
        }
        // a SurfaceView keeps its last picture after the stream stops: cover it until a new picture plays
        if (job.status != Status.Playing && job.status != Status.Paused && job.status != Status.Ended) Box(Modifier.matchParentSize().background(Color.Black))
        when (job.status) {
            Status.Connecting -> {
                var noPicture by remember(job) { mutableStateOf(false) }
                LaunchedEffect(job) { kotlinx.coroutines.delay(10_000); noPicture = true }
                Text(if (noPicture) t(R.string.no_cam_picture) else "…", color = Color(0xCCFFFFFF), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(24.dp))
            }
            Status.Error -> Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.ErrorOutline, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.error)
                Text(job.error ?: t(R.string.error_generic), style = MaterialTheme.typography.titleMedium, color = Color.White, textAlign = TextAlign.Center)
            }
            Status.Ended -> Text(t(R.string.rec_ended), color = Color.White, style = MaterialTheme.typography.titleLarge)
            else -> {}
        }
    }
}

/** Dark pill used for on-picture labels. */
fun Modifier.pill() = this.background(Color(0xAA000000), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 6.dp)
