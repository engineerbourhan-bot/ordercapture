package com.warehouse.ordercapture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CallMonitorService : Service() {

    companion object {
        const val ACTION_START = "oc_start"
        const val ACTION_STOP = "oc_stop"
        const val CHANNEL_ID = "oc_monitor"
        const val NOTIF_ID = 101

        @Volatile
        var running = false
    }

    private lateinit var audioManager: AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private var recorder: MediaRecorder? = null
    private var outFile: File? = null
    private var recStartTime = 0L
    private var pendingStart = false

    // Audio sources to try, in order of preference for call capture
    private val audioSources = intArrayOf(
        MediaRecorder.AudioSource.VOICE_RECOGNITION,
        MediaRecorder.AudioSource.MIC,
        MediaRecorder.AudioSource.VOICE_COMMUNICATION
    )

    private val poller = object : Runnable {
        override fun run() {
            try {
                val mode = audioManager.mode
                val inCall = mode == AudioManager.MODE_IN_CALL ||
                        mode == AudioManager.MODE_IN_COMMUNICATION
                if (inCall && recorder == null && !pendingStart) {
                    pendingStart = true
                    // small delay so telephony fully grabs/releases devices first
                    handler.postDelayed({ attemptStart(0) }, 1200)
                } else if (!inCall && recorder != null) {
                    stopRecording()
                }
            } catch (_: Exception) {
            }
            handler.postDelayed(this, 800)
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                cleanup()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                startAsForeground("Monitoring calls — auto recording ON")
                running = true
                handler.removeCallbacks(poller)
                handler.post(poller)
            }
        }
        return START_STICKY
    }

    private fun startAsForeground(text: String) {
        val notif = buildNotification(text)
        if (Build.VERSION.SDK_INT >= 29) {
            ServiceCompat.startForeground(
                this, NOTIF_ID, notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun attemptStart(sourceIdx: Int) {
        if (recorder != null) { pendingStart = false; return }
        // call might have already ended during the delay
        val mode = audioManager.mode
        val inCall = mode == AudioManager.MODE_IN_CALL ||
                mode == AudioManager.MODE_IN_COMMUNICATION
        if (!inCall) { pendingStart = false; return }

        if (sourceIdx >= audioSources.size) {
            pendingStart = false
            notifyUser("⚠️ Could not record this call (mic blocked by phone)")
            return
        }

        try {
            val dir = File(filesDir, "recordings").apply { mkdirs() }
            val name = "call_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .format(Date()) + ".m4a"
            val file = File(dir, name)

            val rec = if (Build.VERSION.SDK_INT >= 31)
                MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()

            rec.setAudioSource(audioSources[sourceIdx])
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioSamplingRate(16000)
            rec.setAudioEncodingBitRate(48000)
            rec.setAudioChannels(1)
            rec.setOutputFile(file.absolutePath)
            rec.prepare()
            rec.start()

            recorder = rec
            outFile = file
            recStartTime = System.currentTimeMillis()
            pendingStart = false
            updateNotification("● Recording call…")
        } catch (e: Exception) {
            try { recorder?.release() } catch (_: Exception) {}
            recorder = null
            // try the next audio source after a short pause
            handler.postDelayed({ attemptStart(sourceIdx + 1) }, 1500)
        }
    }

    private fun stopRecording() {
        val rec = recorder ?: return
        val file = outFile
        recorder = null
        outFile = null
        try { rec.stop() } catch (_: Exception) {}
        try { rec.release() } catch (_: Exception) {}

        val durationSec = (System.currentTimeMillis() - recStartTime) / 1000
        if (file != null) {
            if (durationSec < 3 || file.length() < 2048) {
                file.delete() // too short, mode flicker
            } else {
                notifyUser("✅ Call recorded (${durationSec}s) — open app to extract order")
            }
        }
        updateNotification("Monitoring calls — auto recording ON")
    }

    private fun cleanup() {
        running = false
        handler.removeCallbacks(poller)
        if (recorder != null) stopRecording()
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ─── Notifications ───
    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(
                CHANNEL_ID, "OrderCapture Monitor",
                NotificationManager.IMPORTANCE_LOW
            )
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("OrderCapture")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIF_ID, buildNotification(text))
    }

    private fun notifyUser(text: String) {
        val pi = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_save)
            .setContentTitle("OrderCapture")
            .setContentText(text)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify((System.currentTimeMillis() % 10000).toInt() + 200, n)
    }
}
