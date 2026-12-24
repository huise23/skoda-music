package com.skodamusic.app.player

import android.content.Context
import android.net.Uri
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.DefaultLoadControl
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.SimpleExoPlayer
import com.google.android.exoplayer2.audio.AudioAttributes as ExoAudioAttributes
import com.google.android.exoplayer2.source.DefaultMediaSourceFactory
import com.google.android.exoplayer2.upstream.DataSource

interface PlaybackEngineCallback {
    fun onPrepared()
    fun onCompletion()
    fun onError(code: Int, detail: String)
    fun onBufferingStart()
    fun onBufferingEnd()
    fun onPlayStateChanged(isPlaying: Boolean, reason: String) {}
}

interface PlaybackEngine {
    fun prepare(source: Uri, callback: PlaybackEngineCallback)
    fun play(): Boolean
    fun pause()
    fun seekTo(positionMs: Long): Boolean
    fun isPlaying(): Boolean
    fun audioSessionId(): Int
    fun currentPositionMs(): Long
    fun durationMs(): Long
    fun release()
}

class ExoPlaybackEngine(
    private val context: Context,
    private val dataSourceFactory: DataSource.Factory,
    private val log: (String) -> Unit,
    private val minBufferMs: Int = 8_000,
    maxBufferMs: Int = 50_000,
    private val playbackBufferMs: Int = 3_000,
    private val rebufferMs: Int = 1_000
) : PlaybackEngine {
    private var exoPlayer: SimpleExoPlayer? = null
    private val maxBufferMsValue = maxBufferMs

    override fun prepare(source: Uri, callback: PlaybackEngineCallback) {
        releaseInternal()
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                minBufferMs,
                maxBufferMsValue,
                playbackBufferMs,
                rebufferMs
            )
            .build()
        val player = SimpleExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
        exoPlayer = player

        var preparedNotified = false
        var buffering = false
        var lastReportedEffectivePlaying: Boolean? = null

        fun notifyEffectivePlayState(reason: String) {
            if (!preparedNotified) {
                return
            }
            val state = player.playbackState
            if (state == Player.STATE_IDLE || state == Player.STATE_ENDED) {
                return
            }
            val effectivePlaying = player.playWhenReady &&
                player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
            if (lastReportedEffectivePlaying == effectivePlaying) {
                return
            }
            lastReportedEffectivePlaying = effectivePlaying
            log("engine effectivePlayState=$effectivePlaying reason=$reason state=$state pwr=${player.playWhenReady} suppress=${player.playbackSuppressionReason}")
            callback.onPlayStateChanged(effectivePlaying, reason)
        }

        player.setAudioAttributes(
            ExoAudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .build(),
            true
        )
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING -> {
                        if (!buffering) {
                            buffering = true
                            callback.onBufferingStart()
                        }
                    }
                    Player.STATE_READY -> {
                        if (!preparedNotified) {
                            preparedNotified = true
                            lastReportedEffectivePlaying = player.playWhenReady &&
                                player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
                            callback.onPrepared()
                        }
                        if (buffering) {
                            buffering = false
                            callback.onBufferingEnd()
                        }
                        notifyEffectivePlayState("state_ready")
                    }
                    Player.STATE_ENDED -> {
                        lastReportedEffectivePlaying = false
                        callback.onCompletion()
                    }
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                val reasonLabel = when (reason) {
                    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "audio_focus_loss"
                    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "becoming_noisy"
                    Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "remote"
                    Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "user_request"
                    else -> "pwr_reason_$reason"
                }
                notifyEffectivePlayState(reasonLabel)
            }

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                val reasonLabel = when (playbackSuppressionReason) {
                    Player.PLAYBACK_SUPPRESSION_REASON_NONE -> "suppression_cleared"
                    Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS -> "audio_focus_transient_loss"
                    else -> "suppression_$playbackSuppressionReason"
                }
                notifyEffectivePlayState(reasonLabel)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (preparedNotified && player.playbackState == Player.STATE_READY) {
                    if (!isPlaying && lastReportedEffectivePlaying == true) {
                        notifyEffectivePlayState("is_playing_false")
                    } else if (isPlaying && lastReportedEffectivePlaying == false) {
                        notifyEffectivePlayState("is_playing_true")
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                callback.onError(error.errorCode, error.message ?: error.javaClass.simpleName)
            }
        })
        player.setMediaItem(MediaItem.fromUri(source))
        player.prepare()
    }

    override fun play(): Boolean {
        val player = exoPlayer ?: return false
        return try {
            player.playWhenReady = true
            player.play()
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun pause() {
        try {
            exoPlayer?.pause()
        } catch (_: Exception) {
        }
    }

    override fun seekTo(positionMs: Long): Boolean {
        val player = exoPlayer ?: return false
        return try {
            player.seekTo(positionMs.coerceAtLeast(0L))
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun isPlaying(): Boolean {
        return try {
            exoPlayer?.isPlaying == true
        } catch (_: Exception) {
            false
        }
    }

    override fun audioSessionId(): Int {
        return try {
            exoPlayer?.audioSessionId ?: -1
        } catch (_: Exception) {
            -1
        }
    }

    override fun currentPositionMs(): Long {
        return try {
            exoPlayer?.currentPosition ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    override fun durationMs(): Long {
        return try {
            val value = exoPlayer?.duration ?: -1L
            if (value <= 0L) -1L else value
        } catch (_: Exception) {
            -1L
        }
    }

    override fun release() {
        releaseInternal()
    }

    private fun releaseInternal() {
        val player = exoPlayer ?: return
        try {
            player.stop()
        } catch (_: Exception) {
        }
        try {
            player.release()
        } catch (_: Exception) {
        }
        exoPlayer = null
    }
}
