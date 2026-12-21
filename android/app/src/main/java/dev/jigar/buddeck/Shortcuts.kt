package dev.jigar.buddeck

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.View
import android.widget.RemoteViews

/** Home screen widget: battery, low latency and next EQ. */
class Widget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = update(c)

    companion object {
        fun update(c: Context) {
            val m = AppWidgetManager.getInstance(c) ?: return
            val me = ComponentName(c, Widget::class.java)
            if (m.getAppWidgetIds(me).isNotEmpty()) m.updateAppWidget(me, views(c, Hub.state))
        }
        fun views(c: Context, s: BudsState) = RemoteViews(c.packageName, R.layout.widget).apply {
            fun pct(b: Battery?) = b?.let { "${it.percent}%" } ?: "--"
            setTextViewText(R.id.left, pct(s.left)); setTextViewText(R.id.right, pct(s.right)); setTextViewText(R.id.box, pct(s.case))
            val ready = s.phase == Phase.READY
            setTextViewText(R.id.latency, if (!ready) "Connect" else if (s.lowLatency == true) "Low latency on" else "Low latency off")
            val one = s.model != Model.BUDS
            setTextViewText(R.id.left_label, if (one) "Battery" else "Left")
            setViewVisibility(R.id.right_side, if (one) View.GONE else View.VISIBLE); setViewVisibility(R.id.box_side, if (one) View.GONE else View.VISIBLE)
            setTextViewText(R.id.eq, "EQ: ${BudsService.eqName(c)}")
            setInt(R.id.latency, "setBackgroundResource", if (ready && s.lowLatency == true) R.drawable.pill_on else R.drawable.pill)
            setTextColor(R.id.latency, c.getColor(if (ready && s.lowLatency == true) R.color.on_accent else R.color.text))
            val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            setOnClickPendingIntent(R.id.root, open)
            setOnClickPendingIntent(R.id.latency, BudsService.pending(c, if (ready) BudsService.TOGGLE_LATENCY else BudsService.RECONNECT))
            setOnClickPendingIntent(R.id.eq, BudsService.pending(c, BudsService.NEXT_EQ))
        }
    }
}

/** Quick Settings tile that steps through the EQ presets. */
class EqTile : TileService() {
    override fun onStartListening() { qsTile?.apply { state = Tile.STATE_ACTIVE; label = "EQ: ${BudsService.eqName(this@EqTile)}"; updateTile() } }
    override fun onClick() { BudsService.start(this, BudsService.NEXT_EQ); Hub.main.postDelayed(::onStartListening, 400) }
}

/** Quick Settings tile for low latency. */
class LatencyTile : TileService() {
    override fun onStartListening() {
        val s = Hub.state
        qsTile?.apply {
            state = if (s.phase != Phase.READY) Tile.STATE_UNAVAILABLE else if (s.lowLatency == true) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }
    override fun onClick() { val on = Hub.state.lowLatency ?: return; BudsService.command { setLowLatency(!on) } }

    companion object { fun refresh(c: Context) = try { requestListeningState(c, ComponentName(c, LatencyTile::class.java)) } catch (_: RuntimeException) {} }
}
