package com.mxfia19.twitchunblock.player

import com.mxfia19.twitchunblock.core.Format
import com.mxfia19.twitchunblock.core.Gql
import com.mxfia19.twitchunblock.core.Http
import com.mxfia19.twitchunblock.core.Logger
import com.mxfia19.twitchunblock.core.Workers
import com.mxfia19.twitchunblock.core.arr
import com.mxfia19.twitchunblock.core.int
import com.mxfia19.twitchunblock.core.long
import com.mxfia19.twitchunblock.core.obj
import com.mxfia19.twitchunblock.core.objects
import com.mxfia19.twitchunblock.core.str

/**
 * Titre du moment pendant la VOD d'un live : Twitch ne garde que le dernier
 * titre, le Worker note chaque nouveau titre pendant le live
 * (/api/vod-titles, depuis le 2 janvier 2027). Comme getVodTitles,
 * vodTitleAt et followVodTitles du site. Une 404 (route pas encore
 * déployée) ou une panne ne change rien : le titre de la VOD reste.
 */
object VodTitles {
    /** Début des relevés du Worker (2 janvier 2027, 00:00 UTC) : rien à
     *  demander pour une VOD commencée avant. */
    const val SINCE = 1_798_848_000_000L
    /** Premier titre noté dans les 10 premières minutes : valable dès le
     *  début (le Worker regarde toutes les 2 à 4 minutes). */
    private const val FIRST_WINDOW_MS = 10 * 60_000L

    data class Entry(val at: Long, val title: String)

    /** Début de l'archive (ms) et titres notés pendant elle, dans l'ordre. */
    class Timeline(val start: Long, val titles: List<Entry>)

    /** Réponses déjà reçues, par VOD : une seule requête au Worker par VOD,
     *  relances et réouvertures comprises (30 au plus). */
    private val cache = object : LinkedHashMap<String, Timeline>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Timeline>?): Boolean = size > 30
    }

    /** Titres notés pendant la VOD `id` de la chaîne `login` (en minuscules) ;
     *  null pour une VOD qui n'est pas l'archive d'un live, ou plus ancienne
     *  que les relevés. Liste vide : rien de noté, ou pas de réponse. */
    suspend fun load(id: String, login: String): Timeline? {
        synchronized(cache) { cache[id] }?.let { return it }
        val q = "query(\$id: ID!) { video(id: \$id) { createdAt broadcastType lengthSeconds } }"
        val v = Gql.request(q, Gql.vars("id" to id))?.obj("video") ?: return null
        if (v.str("broadcastType")?.uppercase() != "ARCHIVE") return null
        val start = Format.parseDate(v.str("createdAt")) ?: return null
        val length = v.int("lengthSeconds") ?: 0
        if (start < SINCE || length <= 0) return null
        val json = Workers.json("/api/vod-titles?login=${Http.encode(login)}&from=$start&to=${start + length * 1000L}")
        val titles = json?.arr("titles")?.objects().orEmpty().mapNotNull { o ->
            val at = o.long("at") ?: return@mapNotNull null
            val title = o.str("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Entry(at, title)
        }.sortedBy { it.at }
        if (titles.isNotEmpty()) Logger.trace("PLAYER", "Titres du live notés pendant la VOD", "$id · ${titles.size}")
        val timeline = Timeline(start, titles)
        synchronized(cache) { cache[id] = timeline }
        return timeline
    }

    /** Titre du live à la position `positionMs` de sa VOD, commencée à
     *  `start` (ms) : le dernier noté avant, ou le premier s'il l'a été dans
     *  les 10 premières minutes ; null sinon (le titre de la VOD). */
    fun at(titles: List<Entry>, start: Long, positionMs: Long): String? {
        val at = start + maxOf(0L, positionMs)
        var current: String? = null
        for (x in titles) {
            if (x.at > at) break
            current = x.title
        }
        if (current == null && titles.isNotEmpty() && titles[0].at - start <= FIRST_WINDOW_MS) current = titles[0].title
        return current
    }
}
