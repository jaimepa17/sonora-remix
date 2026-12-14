package io.github.jaimepa17.sonoraremix.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import io.github.jaimepa17.sonoraremix.MainActivity
import io.github.jaimepa17.sonoraremix.core.SonoraCoreHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.sonora_android_core.PlaybackStatus

class SonoraGlanceWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snapshot = SonoraCoreHolder.playback.value
        provideContent {
            GlanceTheme {
                WidgetContent(
                    title = snapshot.currentTrack?.title ?: "Sonora Remix",
                    artist = snapshot.currentTrack?.artists ?: "Toca para abrir",
                    playing = snapshot.status == PlaybackStatus.PLAYING ||
                        snapshot.status == PlaybackStatus.LOADING,
                )
            }
        }
    }

    companion object {
        suspend fun updateAll(context: Context) {
            runCatching {
                val manager = GlanceAppWidgetManager(context)
                val ids = manager.getGlanceIds(SonoraGlanceWidget::class.java)
                val widget = SonoraGlanceWidget()
                ids.forEach { widget.update(context, it) }
            }
        }
    }
}

@Composable
private fun WidgetContent(
    title: String,
    artist: String,
    playing: Boolean,
) {
    Row(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(GlanceTheme.colors.widgetBackground)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .clickable(actionRunCallback<OpenAppAction>()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = GlanceModifier.defaultWeight()) {
            Text(
                text = title,
                maxLines = 1,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
            Text(
                text = artist,
                maxLines = 1,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 12.sp,
                ),
            )
        }
        Spacer(modifier = GlanceModifier.width(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "⏮",
                style = TextStyle(color = GlanceTheme.colors.primary, fontSize = 18.sp),
                modifier = GlanceModifier
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .clickable(actionRunCallback<PrevTrackAction>()),
            )
            Text(
                text = if (playing) "⏸" else "▶",
                style = TextStyle(
                    color = GlanceTheme.colors.primary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                ),
                modifier = GlanceModifier
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .clickable(actionRunCallback<TogglePlayAction>()),
            )
            Text(
                text = "⏭",
                style = TextStyle(color = GlanceTheme.colors.primary, fontSize = 18.sp),
                modifier = GlanceModifier
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .clickable(actionRunCallback<NextTrackAction>()),
            )
        }
    }
}

class OpenAppAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        context.startActivity(intent)
    }
}

class TogglePlayAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        withContext(Dispatchers.IO) {
            SonoraCoreHolder.initialize(context)
            SonoraCoreHolder.core().togglePlayPause()
        }
        SonoraGlanceWidget.updateAll(context)
    }
}

class PrevTrackAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        withContext(Dispatchers.IO) {
            SonoraCoreHolder.initialize(context)
            SonoraCoreHolder.core().previousTrack()
        }
        SonoraGlanceWidget.updateAll(context)
    }
}

class NextTrackAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        withContext(Dispatchers.IO) {
            SonoraCoreHolder.initialize(context)
            SonoraCoreHolder.core().nextTrack()
        }
        SonoraGlanceWidget.updateAll(context)
    }
}

class SonoraGlanceWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SonoraGlanceWidget()
}
