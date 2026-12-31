package org.scrib.transcriber

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal data class PlaybackState(
    val isReady: Boolean = false,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val error: String? = null
)

internal class AudioPlaybackController(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var mediaPlayer: MediaPlayer? = null
    private var focusRequest: AudioFocusRequest? = null
    private var resumeOnFocusGain = false

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state

    private val audioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeOnFocusGain = false
                pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (_state.value.isPlaying) {
                    resumeOnFocusGain = true
                    pause()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                runCatching { mediaPlayer?.setVolume(0.25f, 0.25f) }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                runCatching { mediaPlayer?.setVolume(1.0f, 1.0f) }
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    startPlaybackInternal()
                }
            }
        }
    }

    fun prepare(source: RetainedAudioStore.AudioSource) {
        release()
        val player = MediaPlayer()
        mediaPlayer = player
        try {
            player.setAudioAttributes(audioAttributes)
            when (source) {
                is RetainedAudioStore.AudioSource.LocalFile -> player.setDataSource(source.file.absolutePath)
                is RetainedAudioStore.AudioSource.ContentUri -> player.setDataSource(appContext, source.uri)
            }
            player.setOnPreparedListener { mp ->
                val duration = runCatching { mp.duration.toLong().coerceAtLeast(0L) }.getOrDefault(0L)
                _state.value = PlaybackState(
                    isReady = true,
                    isPlaying = false,
                    positionMs = 0L,
                    durationMs = duration
                )
            }
            player.setOnCompletionListener { mp ->
                val duration = _state.value.durationMs
                runCatching { mp.seekTo(0) }
                abandonFocus()
                _state.value = _state.value.copy(
                    isPlaying = false,
                    positionMs = duration
                )
            }
            player.setOnErrorListener { _, what, extra ->
                Log.w(LOG_TAG, "MediaPlayer error what=$what extra=$extra")
                abandonFocus()
                _state.value = PlaybackState(error = "Unable to play audio ($what/$extra)")
                true
            }
            player.prepareAsync()
        } catch (t: Throwable) {
            Log.w(LOG_TAG, "Failed to prepare audio source", t)
            release()
            _state.value = PlaybackState(error = t.message ?: "Unable to open audio")
        }
    }

    fun togglePlayPause() {
        val current = _state.value
        if (!current.isReady) return
        if (current.isPlaying) {
            resumeOnFocusGain = false
            pause()
        } else {
            if (current.durationMs > 0L && current.positionMs >= current.durationMs - 150L) {
                runCatching { mediaPlayer?.seekTo(0) }
            }
            startPlaybackInternal()
        }
    }

    fun pause() {
        val mp = mediaPlayer ?: return
        runCatching {
            if (mp.isPlaying) {
                mp.pause()
            }
            val pos = mp.currentPosition.toLong().coerceAtLeast(0L)
            _state.value = _state.value.copy(isPlaying = false, positionMs = pos)
        }
        abandonFocus()
    }

    fun seekTo(positionMs: Long, autoPlay: Boolean = false) {
        val mp = mediaPlayer ?: return
        if (!_state.value.isReady) return
        val maxMs = _state.value.durationMs
        val clamped = if (maxMs > 0L) positionMs.coerceIn(0L, maxMs) else positionMs.coerceAtLeast(0L)
        runCatching {
            mp.seekTo(clamped.toInt())
            _state.value = _state.value.copy(positionMs = clamped)
        }
        if (autoPlay && !_state.value.isPlaying) {
            startPlaybackInternal()
        }
    }

    fun skipBy(deltaMs: Long) {
        val current = _state.value
        if (!current.isReady) return
        seekTo(current.positionMs + deltaMs, autoPlay = current.isPlaying)
    }

    fun pollPosition() {
        val mp = mediaPlayer ?: return
        if (!_state.value.isReady) return
        runCatching {
            val pos = mp.currentPosition.toLong().coerceAtLeast(0L)
            val playing = mp.isPlaying
            val prev = _state.value
            if (pos != prev.positionMs || playing != prev.isPlaying) {
                _state.value = prev.copy(positionMs = pos, isPlaying = playing)
            }
        }
    }

    private fun startPlaybackInternal() {
        val mp = mediaPlayer ?: return
        if (!_state.value.isReady) return
        if (!requestFocus()) return
        runCatching {
            mp.start()
            val pos = mp.currentPosition.toLong().coerceAtLeast(0L)
            _state.value = _state.value.copy(isPlaying = true, positionMs = pos)
        }.onFailure { t ->
            Log.w(LOG_TAG, "Failed to start playback", t)
            abandonFocus()
        }
    }

    private fun requestFocus(): Boolean {
        val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(audioAttributes)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
            .also { focusRequest = it }
        return audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonFocus() {
        focusRequest?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
    }

    fun release() {
        resumeOnFocusGain = false
        abandonFocus()
        mediaPlayer?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
        mediaPlayer = null
        _state.value = PlaybackState()
    }

    private companion object {
        const val LOG_TAG = "AudioPlaybackController"
    }
}
