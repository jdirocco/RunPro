package com.runpro.wear.tile

import android.content.Context
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import androidx.wear.tiles.TileUpdateRequester
import com.google.common.util.concurrent.ListenableFuture
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.service.ServiceStartPolicy
import com.runpro.wear.MainActivity
import com.runpro.wear.R

/**
 * The phase of the run in this process, for the tile (#26). The service sets it at every phase change; a
 * process without a service has no run, so [RunPhase.IDLE] is right.
 */
object RunTileState {
    @Volatile var phase: RunPhase = RunPhase.IDLE
}

/**
 * The tile that starts a run (#26): one tap opens RunPro and gets ready (the warm-up of **Get ready**), or,
 * during a run, brings the runner back to it. The tile never talks to the recording service: the activity
 * checks permissions and the phase before it sends anything, exactly as for the button.
 */
class RunTileService : TileService() {
    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest
    ): ListenableFuture<TileBuilders.Tile> = immediate(RunTile.tile(this, RunTileState.phase))

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest
    ): ListenableFuture<ResourceBuilders.Resources> = immediate(
        ResourceBuilders.Resources.Builder().setVersion(RunTile.RESOURCES_VERSION).build()
    )

    private fun <T : Any> immediate(value: T): ListenableFuture<T> =
        CallbackToFutureAdapter.getFuture { completer ->
            completer.set(value)
            "runpro-tile"
        }

    companion object {
        /** Asks the system to redraw the tile; safe when no tile is added. */
        fun requestUpdate(context: Context) = requestUpdate(context) { getUpdater(it) }

        /**
         * The updater binds to the system asynchronously and unbinds when done, so it must hold the
         * application context: a [android.app.Service] context is unbound when the service is destroyed,
         * and the late unbind then crashed the process right after a run stopped (#171).
         */
        internal fun requestUpdate(context: Context, updater: (Context) -> TileUpdateRequester) {
            updater(context.applicationContext).requestUpdate(RunTileService::class.java)
        }
    }
}

/** The tile layout for [phase]; separate from the service so tests can read it. */
internal object RunTile {
    const val RESOURCES_VERSION = "1"

    /** Extra on the launch intent: the runner asked to get ready from the tile. */
    const val EXTRA_ACTION = "com.runpro.wear.tile.ACTION"
    const val ACTION_GET_READY = "get_ready"
    const val ACTION_OPEN = "open"

    private const val BUTTON_COLOR = 0xFF2E7D32.toInt()
    private const val TEXT_COLOR = 0xFFFFFFFF.toInt()
    private const val BUTTON_HEIGHT_DP = 52f
    private const val BUTTON_WIDTH_DP = 140f
    private const val CORNER_DP = 26f
    private const val TITLE_SP = 16f
    private const val SPACE_DP = 8f

    fun tile(context: Context, phase: RunPhase): TileBuilders.Tile = TileBuilders.Tile.Builder()
        .setResourcesVersion(RESOURCES_VERSION)
        .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout(context, phase)))
        .build()

    fun layout(context: Context, phase: RunPhase): LayoutElementBuilders.LayoutElement {
        val running = ServiceStartPolicy.needsForeground(phase)
        val title = context.getString(if (running) statusText(phase) else R.string.app_name)
        val label = context.getString(if (running) R.string.tile_back else R.string.run_get_ready)
        val action = if (running) ACTION_OPEN else ACTION_GET_READY
        return LayoutElementBuilders.Box.Builder()
            .setWidth(expand())
            .setHeight(expand())
            .addContent(
                LayoutElementBuilders.Column.Builder()
                    .addContent(text(title, TITLE_SP))
                    .addContent(
                        LayoutElementBuilders.Spacer.Builder().setHeight(dp(SPACE_DP)).build()
                    )
                    .addContent(button(context, label, action))
                    .build()
            )
            .build()
    }

    private fun button(context: Context, label: String, action: String) =
        LayoutElementBuilders.Box.Builder()
            .setWidth(dp(BUTTON_WIDTH_DP))
            .setHeight(dp(BUTTON_HEIGHT_DP))
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setClickable(
                        ModifiersBuilders.Clickable.Builder()
                            .setId(action)
                            .setOnClick(launch(context, action))
                            .build()
                    )
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(argb(BUTTON_COLOR))
                            .setCorner(
                                ModifiersBuilders.Corner.Builder().setRadius(dp(CORNER_DP)).build()
                            )
                            .build()
                    )
                    .setSemantics(
                        ModifiersBuilders.Semantics.Builder().setContentDescription(label).build()
                    )
                    .build()
            )
            .addContent(text(label, TITLE_SP))
            .build()

    private fun launch(context: Context, action: String) = ActionBuilders.LaunchAction.Builder()
        .setAndroidActivity(
            ActionBuilders.AndroidActivity.Builder()
                .setPackageName(context.packageName)
                .setClassName(MainActivity::class.java.name)
                .addKeyToExtraMapping(
                    EXTRA_ACTION,
                    ActionBuilders.AndroidStringExtra.Builder().setValue(action).build()
                )
                .build()
        )
        .build()

    private fun text(value: String, size: Float) = LayoutElementBuilders.Text.Builder()
        .setText(value)
        .setFontStyle(
            LayoutElementBuilders.FontStyle.Builder()
                .setSize(sp(size))
                .setColor(argb(TEXT_COLOR))
                .build()
        )
        .build()

    private fun statusText(phase: RunPhase): Int = when (phase) {
        RunPhase.PAUSED -> R.string.run_paused
        RunPhase.RUNNING -> R.string.run_recording
        else -> R.string.run_starting
    }
}
