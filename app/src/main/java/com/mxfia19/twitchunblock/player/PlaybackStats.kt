package com.mxfia19.twitchunblock.player

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData

/**
 * Statistiques vidéo d'une lecture (menu du lecteur → « Statistiques
 * vidéo », téléphone et TV), comme celles de Twitch : ce que le lecteur sait
 * déjà (format en cours, mémoire tampon, retard sur le direct), plus ce que
 * disent ses événements (AnalyticsListener) : bande passante estimée, débit
 * réel des derniers segments, images perdues, serveur des segments.
 * Événements reçus sur le fil principal, relus par le panneau chaque seconde.
 */
@OptIn(UnstableApi::class)
class PlaybackStats(private val player: ExoPlayer) : AnalyticsListener {
    /** Ce que montre le panneau à un instant donné (null : inconnu). */
    data class Snapshot(
        val width: Int?, val height: Int?,
        /** Images affichées par seconde (mesuré), et celles annoncées par le flux. */
        val fps: Double?, val declaredFps: Float?,
        val videoCodec: String?, val audioCodec: String?,
        /** Débit de la qualité en cours (bits/s) : celui des derniers segments
         *  reçus, sinon celui annoncé par la liste. */
        val bitrate: Long?,
        val bandwidth: Long?,
        val bufferMs: Long,
        /** Retard sur le direct (ms) ; null hors direct ou inconnu. */
        val latencyMs: Long?,
        val dropped: Int,
        /** Serveur des derniers segments reçus. */
        val host: String?,
    )

    private var bandwidth = 0L
    /** Derniers segments reçus : octets et durée de vidéo (ms). */
    private val chunks = ArrayDeque<Pair<Long, Long>>()
    private var host: String? = null
    /** Compteurs du décodeur vidéo en cours, et ceux des décodeurs déjà
     *  fermés pendant cette lecture (un changement de source en ouvre un autre). */
    private var counters: DecoderCounters? = null
    private var countersGen = 0
    private var gen = 0
    private var droppedBefore = 0
    /** Images affichées au dernier relevé, et quand : la cadence mesurée. */
    private var lastRendered = -1
    private var lastAt = 0L
    private var fps: Double? = null

    init {
        player.addAnalyticsListener(this)
    }

    /** Nouvelle lecture (PlaybackSession.open) : compteurs remis à zéro ; les
     *  événements tardifs de l'ancienne ne comptent plus. */
    fun reset() {
        gen++
        droppedBefore = 0
        chunks.clear()
        host = null
        lastRendered = -1
        fps = null
    }

    override fun onBandwidthEstimate(eventTime: AnalyticsListener.EventTime, totalLoadTimeMs: Int,
                                     totalBytesLoaded: Long, bitrateEstimate: Long) {
        if (bitrateEstimate > 0) bandwidth = bitrateEstimate
    }

    override fun onLoadCompleted(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo,
                                 mediaLoadData: MediaLoadData) {
        if (mediaLoadData.dataType != C.DATA_TYPE_MEDIA) return
        // Segment de la vidéo (TS : vidéo et son ensemble), pas une piste de son à part.
        if (mediaLoadData.trackType != C.TRACK_TYPE_DEFAULT && mediaLoadData.trackType != C.TRACK_TYPE_VIDEO) return
        val start = mediaLoadData.mediaStartTimeMs
        val end = mediaLoadData.mediaEndTimeMs
        if (start == C.TIME_UNSET || end == C.TIME_UNSET || end <= start || loadEventInfo.bytesLoaded <= 0) return
        chunks.addLast(loadEventInfo.bytesLoaded to (end - start))
        while (chunks.size > 4) chunks.removeFirst()
        host = loadEventInfo.uri.host ?: loadEventInfo.dataSpec.uri.host
    }

    override fun onVideoEnabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) {
        counters = decoderCounters
        countersGen = gen
        lastRendered = -1
    }

    override fun onVideoDisabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) {
        if (decoderCounters === counters) {
            decoderCounters.ensureUpdated()
            if (countersGen == gen) droppedBefore += decoderCounters.droppedBufferCount
            counters = null
        }
    }

    /** Relevé du moment ; appelé chaque seconde (cadence mesurée entre deux appels). */
    fun snapshot(): Snapshot {
        val video: Format? = player.videoFormat
        val audio: Format? = player.audioFormat
        val size = player.videoSize
        val c = counters?.takeIf { countersGen == gen }
        c?.ensureUpdated()
        val rendered = c?.renderedOutputBufferCount
        val now = SystemClock.elapsedRealtime()
        if (rendered != null) {
            if (lastRendered in 0..rendered && now > lastAt) {
                // Pause : 0 image par seconde, ce qui est vrai.
                fps = (rendered - lastRendered) * 1000.0 / (now - lastAt)
            }
            lastRendered = rendered
            lastAt = now
        }
        val measured = chunks.takeIf { it.isNotEmpty() }?.let { list ->
            val ms = list.sumOf { it.second }
            if (ms > 0) list.sumOf { it.first } * 8_000 / ms else null
        }
        val declared = video?.bitrate?.takeIf { it != Format.NO_VALUE }?.toLong()
        val live = player.isCurrentMediaItemLive
        val offset = if (live) player.currentLiveOffset.takeIf { it != C.TIME_UNSET && it >= 0 } else null
        return Snapshot(
            width = size.width.takeIf { it > 0 } ?: video?.width?.takeIf { it > 0 },
            height = size.height.takeIf { it > 0 } ?: video?.height?.takeIf { it > 0 },
            fps = fps,
            declaredFps = video?.frameRate?.takeIf { it > 0 },
            videoCodec = codec(video),
            audioCodec = codec(audio),
            bitrate = measured ?: declared,
            bandwidth = bandwidth.takeIf { it > 0 },
            bufferMs = maxOf(0L, player.totalBufferedDuration),
            latencyMs = offset,
            dropped = droppedBefore + (c?.droppedBufferCount ?: 0),
            host = host,
        )
    }

    companion object {
        /** Codec lisible : celui annoncé (« avc1.4D402A »), sinon le nom du
         *  format (le TS lu sans liste maîtresse ne l'annonce pas). */
        fun codec(f: Format?): String? {
            f ?: return null
            f.codecs?.takeIf { it.isNotBlank() }?.let { return it }
            return when (f.sampleMimeType) {
                "video/avc" -> "H.264"
                "video/hevc" -> "HEVC"
                "video/av01" -> "AV1"
                "video/x-vnd.on2.vp9" -> "VP9"
                "audio/mp4a-latm" -> "AAC"
                "audio/opus" -> "Opus"
                else -> f.sampleMimeType
            }
        }
    }
}
