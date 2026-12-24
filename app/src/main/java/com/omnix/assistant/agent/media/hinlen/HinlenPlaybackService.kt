package com.omnix.assistant.agent.media.hinlen

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import com.omnix.assistant.R
import com.omnix.assistant.core.locale.OwnAppLocale
import com.omnix.assistant.core.notification.OmnixNotificationStyle
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Foreground-сервис плеера Hiňlen: уведомление с кнопками
 * «назад / пауза / дальше / стоп». Сама музыка играет в [HinlenPlayer];
 * сервис держит процесс живым и рисует уведомление по состоянию плеера.
 */
@AndroidEntryPoint
class HinlenPlaybackService : Service() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(OwnAppLocale.wrap(newBase))
    }

    @Inject lateinit var player: HinlenPlayer

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        // startForeground сразу: система требует этого в течение нескольких секунд после старта.
        startForeground(NOTIFICATION_ID, buildNotification(player.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        when (intent?.action) {
            ACTION_TOGGLE -> scope.launch { player.togglePlayPause() }
            ACTION_NEXT -> scope.launch { player.next() }
            ACTION_PREVIOUS -> scope.launch { player.previous() }
            ACTION_STOP -> scope.launch { player.stop() }
        }
        if (watcher == null) {
            watcher = scope.launch {
                player.state.collect { state ->
                    if (!state.active) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        getSystemService(NotificationManager::class.java)
                            ?.notify(NOTIFICATION_ID, buildNotification(state))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, getString(R.string.music_notif_channel), NotificationManager.IMPORTANCE_LOW
        ).apply { setShowBadge(false) }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    private fun buildNotification(state: HlPlayerState): Notification {
        val track = state.track
        // Нажатие на уведомление открывает полноэкранный плеер OMNIX.
        val open = MusicScreenRequest.pendingIntent(this) ?: PendingIntent.getActivity(
            this, 0, Intent(), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val toggleLabel = getString(if (state.playing) R.string.music_action_pause else R.string.music_action_play)
        val toggleIcon = if (state.playing) R.drawable.ic_notif_pause else R.drawable.ic_notif_play
        // Карточка медиаплеера: обложка, название, исполнитель и свои значки кнопок в стиле OMNIX.
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_music)
            .setColor(OmnixNotificationStyle.ACCENT)
            .setShowWhen(false)
            .setContentTitle(track?.title ?: getString(R.string.music_notif_loading))
            .setContentText(if (state.loading && track != null) getString(R.string.music_notif_loading) else track?.artistLine)
            .setContentIntent(open)
            .setOngoing(state.playing)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(action(R.drawable.ic_notif_previous, getString(R.string.music_action_previous), ACTION_PREVIOUS))
            .addAction(action(toggleIcon, toggleLabel, ACTION_TOGGLE))
            .addAction(action(R.drawable.ic_notif_next, getString(R.string.music_action_next), ACTION_NEXT))
            .addAction(action(R.drawable.ic_notif_close, getString(R.string.music_action_stop), ACTION_STOP))
        state.cover?.let { builder.setLargeIcon(it) }
        val style = Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2)
        player.sessionToken?.let { style.setMediaSession(it) }
        return builder.setStyle(style).build()
    }

    private fun action(icon: Int, title: String, action: String): Notification.Action {
        val pending = PendingIntent.getService(
            this, action.hashCode(), Intent(this, HinlenPlaybackService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, icon), title, pending
        ).build()
    }

    companion object {
        private const val CHANNEL_ID = "omnix_music"
        private const val NOTIFICATION_ID = 7420
        const val ACTION_TOGGLE = "com.omnix.assistant.music.TOGGLE"
        const val ACTION_NEXT = "com.omnix.assistant.music.NEXT"
        const val ACTION_PREVIOUS = "com.omnix.assistant.music.PREVIOUS"
        const val ACTION_STOP = "com.omnix.assistant.music.STOP"
    }
}
