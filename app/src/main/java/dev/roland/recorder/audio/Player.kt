package dev.roland.recorder.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PlayerState(val playing: Boolean = false, val positionMs: Long = 0, val durationMs: Long = 0)

/** Something that [Player] can play. Used from the main thread. */
internal interface Track {
    val positionMs: Long
    val durationMs: Long
    fun play()
    fun pause()
    fun seek(positionMs: Long)
    fun release()
}

/** Plays one recording at a time. Call it from the main thread. */
class Player(private val context: Context, private val scope: CoroutineScope, private val onProblem: () -> Unit) {
    private val _state = MutableStateFlow(PlayerState())
    val state = _state.asStateFlow()

    private var track: Track? = null
    private var ticker: Job? = null
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause() }
        .build()

    /** Loads a file off the main thread, because long ones take a moment. Throws if it can't be read. With [quick], the sound is improved on the fly. */
    suspend fun load(uri: Uri, quick: Boolean, positionMs: Long = 0, play: Boolean = false) {
        close()
        val next = if (quick) LiveTrack.open(context, uri, attributes, scope, ::ended) { pause(); onProblem() } else FileTrack.open(context, uri, attributes, ::ended)
        track = next
        val start = positionMs.coerceIn(0, next.durationMs)
        if (start > 0) next.seek(start)
        _state.value = PlayerState(false, start, next.durationMs)
        if (play) play()
    }

    private fun ended() {
        ticker?.cancel()
        track?.seek(0)
        audio.abandonAudioFocusRequest(focus)
        _state.update { it.copy(playing = false, positionMs = 0) }
    }

    fun play() {
        val t = track ?: return
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        t.play()
        _state.update { it.copy(playing = true) }
        ticker?.cancel()
        ticker = scope.launch {
            while (true) {
                _state.update { it.copy(positionMs = t.positionMs) }
                delay(50)
            }
        }
    }

    fun pause() {
        ticker?.cancel()
        track?.pause()
        audio.abandonAudioFocusRequest(focus)
        _state.update { it.copy(playing = false) }
    }

    fun seek(positionMs: Long) {
        track?.seek(positionMs)
        _state.update { it.copy(positionMs = positionMs) }
    }

    fun close() {
        ticker?.cancel()
        if (track != null) audio.abandonAudioFocusRequest(focus)
        track?.release()
        track = null
        _state.value = PlayerState()
    }
}

/** Plays a file as it is. */
private class FileTrack(private val player: MediaPlayer) : Track {
    override val positionMs get() = player.currentPosition.toLong()
    override val durationMs = player.duration.toLong()
    override fun play() = player.start()
    override fun pause() { if (player.isPlaying) player.pause() }
    override fun seek(positionMs: Long) = player.seekTo(positionMs, MediaPlayer.SEEK_CLOSEST)
    override fun release() = player.release()

    companion object {
        suspend fun open(context: Context, uri: Uri, attributes: AudioAttributes, onEnd: () -> Unit): FileTrack {
            val player = MediaPlayer()
            try {
                player.setAudioAttributes(attributes)
                player.setDataSource(context, uri)
                withContext(Dispatchers.IO) { player.prepare() }
            } catch (e: Exception) { // This includes being cancelled because another file was picked.
                player.release()
                throw e
            }
            player.setOnCompletionListener { onEnd() }
            return FileTrack(player)
        }
    }
}
