package com.mxfia19.twitchunblock.ui

import android.view.View
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.mxfia19.twitchunblock.core.AppState
import com.mxfia19.twitchunblock.core.Logger
import com.mxfia19.twitchunblock.player.PlayRequest
import com.mxfia19.twitchunblock.player.PlaybackSession
import com.mxfia19.twitchunblock.player.PlaybackStats
import kotlinx.coroutines.delay
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

/** Panneau « Statistiques vidéo » du lecteur (téléphone et TV) : ouvert ou
 *  fermé par le menu du lecteur, gardé d'une lecture à l'autre pendant que
 *  l'app tourne. */
object VideoStatsUi {
    var open by mutableStateOf(false)

    fun toggle() {
        open = !open
        Logger.info("PLAYER", if (open) "Statistiques vidéo affichées" else "Statistiques vidéo masquées")
    }
}

/**
 * Statistiques vidéo par-dessus l'image, comme celles de Twitch, relues chaque
 * seconde (PlaybackStats) : résolution, images/s, codecs, débit de la qualité
 * en cours, bande passante estimée, mémoire tampon, latence (direct), images
 * perdues, source. `tv` : textes plus grands ; `onClose` : croix (téléphone).
 */
@Composable
fun VideoStatsPanel(session: PlaybackSession, modifier: Modifier = Modifier, tv: Boolean = false, onClose: (() -> Unit)? = null) {
    val stats = session.stats ?: return
    val snap by produceState<PlaybackStats.Snapshot?>(null, stats) {
        while (true) {
            value = stats.snapshot()
            delay(1_000)
        }
    }
    val s = snap ?: return
    val locale = Locale.forLanguageTag(AppState.lang.code)
    val rows = buildList {
        add("stats_resolution" to (if (s.width != null && s.height != null) "${s.width}×${s.height}" else "—"))
        add("stats_fps" to fpsText(s))
        add("stats_codecs" to (listOfNotNull(s.videoCodec, s.audioCodec).joinToString(", ").ifEmpty { "—" }))
        add("stats_bitrate" to (s.bitrate?.let { bitsText(it, locale) } ?: "—"))
        add("stats_bandwidth" to (s.bandwidth?.let { bitsText(it, locale) } ?: "—"))
        add("stats_buffer" to secondsText(s.bufferMs, locale))
        if (session.isLive) add("stats_latency" to (s.latencyMs?.let { secondsText(it, locale) } ?: "—"))
        add("stats_dropped" to NumberFormat.getIntegerInstance(locale).format(s.dropped))
        add("stats_source" to sourceText(session, s.host))
    }
    val label = if (tv) 14.sp else 11.sp
    Column(modifier.widthIn(max = if (tv) 460.dp else 300.dp).clip(RoundedCornerShape(if (tv) 10.dp else 8.dp))
               .background(Color(0xCC000000)).padding(horizontal = if (tv) 14.dp else 9.dp, vertical = if (tv) 10.dp else 6.dp),
           verticalArrangement = Arrangement.spacedBy(if (tv) 3.dp else 1.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(AppState.t("stats_title"), color = Color.White, fontSize = label, fontWeight = FontWeight.Bold,
                 modifier = Modifier.weight(1f, fill = false))
            if (onClose != null) {
                Text("✕", color = Color.White, fontSize = label, fontWeight = FontWeight.Bold,
                     modifier = Modifier.padding(start = 12.dp).clip(RoundedCornerShape(50)).clickable(onClick = onClose)
                         .padding(horizontal = 6.dp, vertical = 1.dp))
            }
        }
        for ((key, value) in rows) {
            Row {
                Text(AppState.t(key), color = Color.White.copy(alpha = 0.65f), fontSize = label, maxLines = 1,
                     modifier = Modifier.padding(end = 10.dp))
                Text(value, color = Color.White, fontSize = label, fontFamily = FontFamily.Monospace, maxLines = 1,
                     overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Images/s mesurées (affichées), et celles annoncées par le flux si elles diffèrent. */
private fun fpsText(s: PlaybackStats.Snapshot): String {
    val measured = s.fps?.roundToInt()
    val declared = s.declaredFps?.roundToInt()
    return when {
        measured != null && declared != null && measured != declared -> "$measured / $declared"
        measured != null -> "$measured"
        declared != null -> "$declared"
        else -> "—"
    }
}

/** Débit en Mb/s (une décimale), en kb/s au-dessous de 1 Mb/s. */
private fun bitsText(bits: Long, locale: Locale): String =
    if (bits >= 1_000_000) String.format(locale, "%.1f Mb/s", bits / 1_000_000.0)
    else String.format(locale, "%d kb/s", (bits / 1000).coerceAtLeast(1))

private fun secondsText(ms: Long, locale: Locale): String = String.format(locale, "%.1f s", ms / 1000.0)

/** Source de la lecture : celle du direct (relais, Twitch, Ma source…),
 *  « Twitch » pour une VOD ou un clip, la VOD téléchargée hors ligne ; le
 *  serveur des derniers segments à la suite. */
private fun sourceText(session: PlaybackSession, host: String?): String {
    val name = when {
        session.request is PlayRequest.Download -> AppState.t("dl_section")
        session.source != null -> sourceName(session.source!!)
        else -> "Twitch"
    }
    return if (host.isNullOrEmpty() || session.isOffline) name else "$name · $host"
}

/** Sous-titres dans le menu ⋮ du téléphone (page 5) : désactivés, ou une des
 *  pistes trouvées ; le choix est retenu (Captions.kt). */
@Composable
fun CaptionsMenuPage(session: PlaybackSession, onClose: () -> Unit) {
    val cc = session.captions ?: return
    val choice = cc.choice
    val labels = cc.labels.ifEmpty { listOf("CC1") }
    // Piste retenue absente de ce flux : c'est la première qui s'affiche.
    val shown = if (choice.isEmpty()) null else choice.takeIf { it in labels } ?: labels.first()
    DropdownMenuItem(text = { Text(AppState.t("captions_off") + if (shown == null) "  ✓" else "") }, onClick = {
        onClose()
        cc.choose(null)
    })
    for (label in labels) {
        DropdownMenuItem(text = { Text(label + if (label == shown) "  ✓" else "") }, onClick = {
            onClose()
            cc.choose(label)
        })
    }
}

/** « Sous-titres : CC1 » ou « Sous-titres : Désactivés » (menus du lecteur). */
fun captionsEntry(session: PlaybackSession): String {
    val choice = session.captions?.choice.orEmpty()
    return AppState.t("captions") + " : " + choice.ifEmpty { AppState.t("captions_off") }
}

/** Sous-titres affichés sur l'image (Captions.showing) ; le chat posé sur
 *  l'image en paysage ne les couvre pas. Relu à chaque recomposition de la vue. */
@OptIn(UnstableApi::class)
fun PlayerView.showCaptions(on: Boolean, inset: ChatOverlayInset? = null) {
    val view = subtitleView ?: return
    val visibility = if (on) View.VISIBLE else View.GONE
    if (view.visibility != visibility) view.visibility = visibility
    if (inset != null) {
        val density = resources.displayMetrics.density
        val left = (inset.start.value * density).roundToInt()
        val right = (inset.end.value * density).roundToInt()
        if (view.paddingLeft != left || view.paddingRight != right) view.setPadding(left, view.paddingTop, right, view.paddingBottom)
    }
}
