package com.labib.vrbox.media

import android.content.Context
import android.graphics.SurfaceTexture
import android.net.Uri
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.ExoPlayer
import java.io.File

enum class VideoMode { FLAT_2D, SBS_3D, VR_180, VR_360 }

data class SubtitleTrack(val groupIndex: Int, val trackIndex: Int, val label: String)

/**
 * ExoPlayer (Media3) rendering into the VR screen's SurfaceTexture.
 * Handles playlist next/previous, resume positions, subtitle selection
 * (embedded tracks + side-loaded .srt next to the video file), speed, volume.
 */
class PlayerController(private val context: Context) {
    val player: ExoPlayer = ExoPlayer.Builder(context).build()
    private val prefs = context.getSharedPreferences("vrbox_resume", Context.MODE_PRIVATE)
    private var surface: Surface? = null

    var playlist: List<VideoItem> = emptyList()
        private set
    var currentIndex: Int = -1
        private set
    val current: VideoItem? get() = playlist.getOrNull(currentIndex)
    var mode: VideoMode = VideoMode.FLAT_2D
    var onCues: ((String) -> Unit)? = null
    var onStateChanged: (() -> Unit)? = null
    var onVideoSize: ((Int, Int) -> Unit)? = null

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) { onStateChanged?.invoke() }
            override fun onIsPlayingChanged(isPlaying: Boolean) { onStateChanged?.invoke() }
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0)
                    onVideoSize?.invoke(videoSize.width, videoSize.height)
            }
            override fun onCues(cueGroup: CueGroup) {
                val text = cueGroup.cues.joinToString("\n") { it.text?.toString() ?: "" }.trim()
                onCues?.invoke(text)
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                currentIndex = player.currentMediaItemIndex
                onStateChanged?.invoke()
            }
        })
    }

    fun attachSurfaceTexture(st: SurfaceTexture) {
        surface?.release()
        surface = Surface(st)
        player.setVideoSurface(surface)
    }

    fun playList(videos: List<VideoItem>, startIndex: Int) {
        saveResume()
        playlist = videos
        currentIndex = startIndex
        val items = videos.map { item ->
            val builder = MediaItem.Builder().setUri(item.uri).setMediaId(item.id.toString())
            // Side-loaded subtitle: same name .srt / .vtt next to the file
            item.path?.let { path ->
                val base = path.substringBeforeLast('.')
                val sub = listOf("$base.srt", "$base.vtt", "$base.ass")
                    .map(::File).firstOrNull { it.exists() }
                if (sub != null) {
                    val mime = if (sub.extension == "vtt") "text/vtt" else "application/x-subrip"
                    builder.setSubtitleConfigurations(
                        listOf(
                            MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(sub))
                                .setMimeType(mime)
                                .setLanguage("und")
                                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                                .build()
                        )
                    )
                }
            }
            builder.build()
        }
        val resumeMs = resumePosition(videos[startIndex])
        player.setMediaItems(items, startIndex, resumeMs)
        player.prepare()
        player.playWhenReady = true
    }

    fun togglePlayPause() {
        if (player.isPlaying) { player.pause(); saveResume() } else player.play()
    }

    fun seekBy(deltaMs: Long) {
        val target = (player.currentPosition + deltaMs).coerceIn(0, player.duration.coerceAtLeast(0))
        player.seekTo(target)
    }

    fun seekToFraction(fraction: Float) {
        val d = player.duration
        if (d > 0) player.seekTo((d * fraction.coerceIn(0f, 1f)).toLong())
    }

    fun next() { saveResume(); if (player.hasNextMediaItem()) player.seekToNextMediaItem() }
    fun previous() { saveResume(); if (player.hasPreviousMediaItem()) player.seekToPreviousMediaItem() }

    fun setVolume(v: Float) { player.volume = v.coerceIn(0f, 1f) }
    fun volume(): Float = player.volume
    fun setSpeed(s: Float) { player.setPlaybackSpeed(s.coerceIn(0.25f, 3f)) }
    fun speed(): Float = player.playbackParameters.speed

    fun subtitleTracks(): List<SubtitleTrack> {
        val out = ArrayList<SubtitleTrack>()
        val tracks: Tracks = player.currentTracks
        tracks.groups.forEachIndexed { gi, group ->
            if (group.type == C.TRACK_TYPE_TEXT) {
                for (ti in 0 until group.length) {
                    val format = group.getTrackFormat(ti)
                    val label = format.label ?: format.language ?: "Subtitle ${out.size + 1}"
                    out += SubtitleTrack(gi, ti, label)
                }
            }
        }
        return out
    }

    /** null = subtitles off. */
    fun selectSubtitle(track: SubtitleTrack?) {
        val builder = player.trackSelectionParameters.buildUpon()
        if (track == null) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            val group = player.currentTracks.groups.getOrNull(track.groupIndex) ?: return
            builder.setOverrideForType(
                TrackSelectionOverride(group.mediaTrackGroup, track.trackIndex)
            )
        }
        player.trackSelectionParameters = builder.build()
    }

    fun resumePosition(item: VideoItem): Long =
        prefs.getLong("pos_${item.id}", 0L)

    fun saveResume() {
        val item = current ?: return
        val pos = player.currentPosition
        val dur = player.duration
        val editor = prefs.edit()
        // Finished (or nearly) -> clear so it starts fresh next time.
        if (dur > 0 && pos > dur - 10_000) editor.remove("pos_${item.id}")
        else if (pos > 5_000) editor.putLong("pos_${item.id}", pos)
        editor.apply()
    }

    fun stop() {
        saveResume()
        player.stop()
        player.clearMediaItems()
        currentIndex = -1
    }

    fun release() {
        saveResume()
        player.setVideoSurface(null)
        surface?.release()
        player.release()
    }
}
