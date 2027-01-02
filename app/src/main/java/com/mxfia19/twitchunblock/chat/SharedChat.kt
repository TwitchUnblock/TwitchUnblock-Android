package com.mxfia19.twitchunblock.chat

import androidx.compose.runtime.mutableStateMapOf
import com.mxfia19.twitchunblock.core.AppState
import com.mxfia19.twitchunblock.core.Gql
import com.mxfia19.twitchunblock.core.Logger
import com.mxfia19.twitchunblock.core.arr
import com.mxfia19.twitchunblock.core.obj
import com.mxfia19.twitchunblock.core.objects
import com.mxfia19.twitchunblock.core.str
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Chat partagé de Twitch (Shared Chat, directs en commun) : plusieurs chaînes
 * partagent un même chat ; chacune reçoit les messages des autres avec les
 * tags IRC source-room-id (chaîne d'origine), source-id (le même message dans
 * chaque chat) et source-badges (ses badges là-bas). Sans compte : la session
 * d'une chaîne par la requête GQL publique sharedChatSession(channelID:), et
 * le nom et l'image d'une chaîne d'origine par users(ids:). Comme l'iPhone et
 * le site.
 */
object SharedChat {
    data class Channel(val id: String, val login: String, val name: String, val avatar: String?)

    /** Chaînes connues par identifiant (sessions lues, chaînes d'origine des
     *  messages) : l'interface se refait quand une arrive. */
    val channels = mutableStateMapOf<String, Channel>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val asked = HashSet<String>()
    private val waiting = LinkedHashSet<String>()
    private var batch: Job? = null

    /** Nom et image d'une chaîne d'origine, demandés une fois, groupés (50
     *  par requête) : les messages d'une session arrivent par rafales. */
    fun lookup(id: String) {
        if (id.isEmpty() || id in channels || !asked.add(id)) return
        waiting += id
        if (batch?.isActive == true) return
        batch = scope.launch {
            delay(300)
            while (waiting.isNotEmpty()) {
                val ids = waiting.take(50)
                waiting.removeAll(ids.toSet())
                val q = "query(\$ids: [ID!]) { users(ids: \$ids) { id login displayName profileImageURL(width: 50) } }"
                val d = Gql.request(q, Gql.vars("ids" to ids))
                if (d == null) {
                    // Sans réponse : redemandé au prochain message de ces chaînes.
                    asked.removeAll(ids.toSet())
                    continue
                }
                for (u in d.arr("users")?.objects().orEmpty()) {
                    val uid = u.str("id") ?: continue
                    val login = u.str("login") ?: continue
                    channels[uid] = Channel(uid, login, u.str("displayName")?.takeIf { it.isNotBlank() } ?: login,
                                            u.str("profileImageURL")?.takeIf { it.startsWith("https://") })
                }
            }
        }
    }

    /** Nom affiché d'une chaîne connue, sinon null. */
    fun name(id: String): String? = channels[id]?.name

    private const val FIELDS = "status participants { status channel { id name displayName owner { profileImageURL(width: 50) } } }"

    /** Chaînes de la session de chat partagé d'une chaîne, elle comprise ;
     *  vide : pas de session ; null : pas de réponse (réseau, refus). */
    suspend fun session(channelId: String): List<Channel>? = sessions(listOf(channelId))?.get(channelId)

    /** Sessions de plusieurs chaînes (cartes des directs), 15 par requête
     *  (plus d'alias, Twitch refuse) ; null si aucune réponse. */
    suspend fun sessions(ids: List<String>): Map<String, List<Channel>>? {
        val out = HashMap<String, List<Channel>>()
        var answered = false
        for (part in ids.filter { it.isNotEmpty() && it.all(Char::isDigit) }.distinct().chunked(15)) {
            val q = "query { " + part.mapIndexed { i, id -> "s$i: sharedChatSession(channelID: \"$id\") { $FIELDS }" }
                .joinToString(" ") + " }"
            val d = Gql.request(q) ?: continue
            answered = true
            part.forEachIndexed { i, id ->
                val s = d.obj("s$i")
                val list = if (s == null || !s.str("status").equals("ACTIVE", ignoreCase = true)) emptyList()
                           else s.arr("participants")?.objects().orEmpty().mapNotNull { p ->
                               if (p.str("status")?.equals("ACTIVE", ignoreCase = true) == false) return@mapNotNull null
                               val c = p.obj("channel") ?: return@mapNotNull null
                               val cid = c.str("id") ?: return@mapNotNull null
                               val login = c.str("name") ?: return@mapNotNull null
                               Channel(cid, login, c.str("displayName")?.takeIf { it.isNotBlank() } ?: login,
                                       c.obj("owner")?.str("profileImageURL")?.takeIf { it.startsWith("https://") })
                           }
                // Une chaîne seule n'est pas un chat partagé.
                val shared = if (list.size > 1) list else emptyList()
                for (c in shared) channels[c.id] = c
                out[id] = shared
            }
        }
        if (!answered && ids.isNotEmpty()) Logger.trace("CHAT", "Chat partagé : sessions sans réponse", "${ids.size} chaînes")
        return if (answered) out else null
    }

    // ── Cartes des directs : « X et Y » ──

    /** Autres chaînes de la session de chaque chaîne des cartes affichées
     *  (identifiants), relues au plus toutes les 3 min. */
    private val partnersOf = mutableStateMapOf<String, List<String>>()
    private val partnersAt = HashMap<String, Long>()
    private val partnersWaiting = LinkedHashSet<String>()
    private var partnersJob: Job? = null

    /** Carte d'un direct affichée : sa session demandée, groupée avec celles
     *  des autres cartes (45 chaînes par tour, 15 par requête). */
    fun requestPartners(channelId: String) {
        if (channelId.isEmpty() || !channelId.all(Char::isDigit)) return
        val now = System.currentTimeMillis()
        if (now - (partnersAt[channelId] ?: 0L) < 180_000) return
        partnersAt[channelId] = now
        partnersWaiting += channelId
        if (partnersJob?.isActive == true) return
        partnersJob = scope.launch {
            delay(400)
            while (partnersWaiting.isNotEmpty()) {
                val ids = partnersWaiting.take(45)
                partnersWaiting.removeAll(ids.toSet())
                val found = sessions(ids) ?: continue
                val at = System.currentTimeMillis()
                for (id in ids) {
                    // Sans réponse pour cette chaîne (requête refusée) : redemandée plus tard.
                    val members = found[id] ?: continue
                    setPartners(id, members.map { it.id }.filter { it != id })
                    // Les autres chaînes de la session sont connues du même coup.
                    for (m in members) {
                        if (m.id == id) continue
                        partnersAt[m.id] = at
                        partnersWaiting.remove(m.id)
                        setPartners(m.id, members.map { it.id }.filter { it != m.id })
                    }
                }
            }
        }
    }

    private fun setPartners(id: String, others: List<String>) {
        if (partnersOf[id] != others) partnersOf[id] = others
    }

    /** Autres chaînes de la session d'une chaîne, connues (carte du direct). */
    fun partners(channelId: String): List<Channel> = partnersOf[channelId].orEmpty().mapNotNull { channels[it] }

    /** « X et Y », « X et 2 autres » : une chaîne et celles qui partagent
     *  son chat (cartes, suivies). `self` en premier. */
    fun collabLabel(self: String, others: List<String>): String = when (others.size) {
        0 -> self
        1 -> AppState.t("collab_two").replace("{a}", self).replace("{b}", others[0])
        else -> AppState.t("collab_more").replace("{a}", self).replace("{n}", others.size.toString())
    }
}
