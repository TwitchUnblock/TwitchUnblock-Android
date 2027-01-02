package com.mxfia19.twitchunblock.player

import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.mxfia19.twitchunblock.core.AppState
import com.mxfia19.twitchunblock.core.Logger
import com.mxfia19.twitchunblock.core.PlayerPrefs
import java.util.Locale

/**
 * Sous-titres codés d'un direct ou d'une VOD (CEA-608 dans la vidéo, que
 * certaines chaînes envoient). Twitch ne les annonce pas dans la liste
 * maîtresse : une qualité fixe les expose d'elle-même (extracteur HLS par
 * défaut de Media3, piste CEA-608 posée d'office dans le TS), la qualité Auto
 * les reçoit par une déclaration ajoutée à sa copie de la liste (declare).
 * La piste de texte reste choisie en silence pour savoir s'il en arrive
 * vraiment : l'entrée « Sous-titres » du lecteur ne se montre qu'une fois un
 * premier texte reçu, et l'image ne les affiche que s'ils sont activés (choix
 * retenu, PlayerPrefs.captions). Comme l'iPhone et le site.
 */
@OptIn(UnstableApi::class)
class Captions(private val player: ExoPlayer) : Player.Listener {
    /** Piste de sous-titres : son libellé (« CC1 », langue) et où la choisir. */
    data class Track(val label: String, val group: TrackGroup, val index: Int, val selected: Boolean)

    /** Pistes de texte du flux en cours (pistes du lecteur). */
    var tracks by mutableStateOf<List<Track>>(emptyList())
        private set

    /** Un premier texte est arrivé pour cette lecture : l'entrée du menu se montre. */
    var available by mutableStateOf(false)
        private set

    /** Libellé retenu (le choix de la personne) ; vide : désactivés. */
    val choice: String get() = PlayerPrefs.captions.value

    /** L'image affiche les sous-titres : il en arrive, et ils sont activés. */
    val showing: Boolean get() = available && choice.isNotEmpty()

    init {
        // Texte choisi même sans langue (le CEA-608 n'en a pas) : la piste est
        // lue en silence, et affichée seulement si activée.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setSelectUndeterminedTextLanguage(true)
            .build()
        player.addListener(this)
    }

    override fun onCues(cueGroup: CueGroup) {
        if (available || cueGroup.cues.none { !it.text.isNullOrBlank() }) return
        available = true
        Logger.info("PLAYER", "Sous-titres reçus", tracks.joinToString(", ") { it.label }.ifEmpty { "piste de texte" } +
            if (choice.isNotEmpty()) " · affichés ($choice)" else " · désactivés")
    }

    override fun onTracksChanged(t: Tracks) {
        val list = ArrayList<Track>()
        for (g in t.groups) {
            if (g.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                list += Track(label(g.getTrackFormat(i)), g.mediaTrackGroup, i, g.isTrackSelected(i))
            }
        }
        tracks = list
        follow()
    }

    /** Autre lecture : l'entrée attend les premiers textes de celle-ci. */
    fun reset() {
        available = false
    }

    /** Choix du menu : un libellé, ou null pour les désactiver ; retenu. */
    fun choose(label: String?) {
        PlayerPrefs.captions.set(label.orEmpty())
        Logger.info("PLAYER", if (label == null) "Sous-titres désactivés" else "Sous-titres activés", label)
        follow()
    }

    /** Libellés proposés dans le menu, sans doublon (une même piste vue dans
     *  deux groupes après un changement de qualité). */
    val labels: List<String> get() = tracks.map { it.label }.distinct()

    /** Piste retenue présente mais pas lue (plusieurs pistes) : choisie. Sans
     *  choix, la sélection par défaut garde une piste pour la détection. */
    private fun follow() {
        val want = choice.takeIf { it.isNotEmpty() } ?: return
        val track = tracks.firstOrNull { it.label == want } ?: return
        if (track.selected) return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(track.group, track.index))
            .build()
    }

    companion object {
        /** Nom d'une piste : celui du flux, sinon sa langue, sinon « CC1 ». */
        fun label(f: Format): String {
            f.label?.takeIf { it.isNotBlank() }?.let { return it }
            f.language?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED }?.let { code ->
                val locale = Locale.forLanguageTag(AppState.lang.code)
                return Locale.forLanguageTag(code).getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
            }
            val channel = f.accessibilityChannel.takeIf { it != Format.NO_VALUE } ?: 1
            return if (f.sampleMimeType == androidx.media3.common.MimeTypes.APPLICATION_CEA708) "Service $channel" else "CC$channel"
        }

        /** Copie de la liste maîtresse jouée en Auto, avec une piste CC1
         *  déclarée : sans déclaration, la préparation de Media3 sans segment
         *  (codecs connus) n'expose aucun sous-titre. Une liste qui en
         *  déclare déjà reste telle quelle. */
        fun declare(master: String): String {
            if (master.contains("CLOSED-CAPTIONS")) return master
            val out = StringBuilder(master.length + 512)
            var declared = false
            for (line in master.lineSequence()) {
                if (line.startsWith("#EXT-X-STREAM-INF:")) {
                    if (!declared) {
                        out.append("#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"tu-cc\",NAME=\"CC1\",INSTREAM-ID=\"CC1\",AUTOSELECT=YES\n")
                        declared = true
                    }
                    out.append(line).append(",CLOSED-CAPTIONS=\"tu-cc\"\n")
                } else {
                    out.append(line).append('\n')
                }
            }
            return out.toString()
        }
    }
}
