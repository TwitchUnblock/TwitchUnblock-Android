package com.mxfia19.twitchunblock.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mxfia19.twitchunblock.core.AppState
import com.mxfia19.twitchunblock.core.Auth
import com.mxfia19.twitchunblock.core.Format
import com.mxfia19.twitchunblock.core.Http
import com.mxfia19.twitchunblock.core.Logger
import com.mxfia19.twitchunblock.core.arr
import com.mxfia19.twitchunblock.core.objects
import com.mxfia19.twitchunblock.core.parseJson
import com.mxfia19.twitchunblock.core.str
import com.mxfia19.twitchunblock.web.TwitchFollow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Ce qui empêche encore d'écrire dans un chat, dit au-dessus du champ
 * (ChatGateLine) avec le compte connecté : pas follower alors que le chat
 * est réservé aux followers, temps de follow qui reste (date du follow lue
 * par Helix), chat réservé aux abonnés, attente du mode lent après un
 * message. Rien pour la chaîne, ses modérateurs et ses VIP. Comme l'avis du
 * chat du site (gateExempt, checkFollow, updateGate). Fil principal.
 */
class ChatGate(private val client: ChatClient, private val scope: CoroutineScope) {
    /** Suivi du compte pour cette chaîne : `following` null quand Twitch n'a
     *  pas répondu (droit absent, réseau) — pas d'avis alors ; `at` : date
     *  du follow (ms) ; `checked` : heure de la dernière lecture. */
    class Follow(val following: Boolean?, val at: Long?, val checked: Long)

    /** null : pas encore lu. */
    var follow by mutableStateOf<Follow?>(null)
        private set
    /** Fin de l'attente du mode lent après notre dernier message (ms), 0 sans. */
    var slowUntil by mutableStateOf(0L)
        private set
    /** « Suivre » de l'avis en cours. */
    var followBusy by mutableStateOf(false)
        private set
    /** Suivie depuis l'avis : le bouton Suivre du lecteur suit (PlayerScreen). */
    var onFollowed: ((String) -> Unit)? = null
    private var job: Job? = null
    private var warned = false

    /** La chaîne, ses modérateurs et ses VIP passent outre ces modes. */
    val exempt: Boolean
        get() = client.isModerator || client.isVip || AppState.isOwnChannel(client.channel)

    /** Date du follow du compte pour cette chaîne (Helix channels/followed,
     *  droit user:read:follows), relue au plus toutes les 5 s (1 s après un
     *  refus de Twitch). */
    fun checkFollow(force: Boolean = false) {
        val me = AppState.user?.id?.takeIf { it.isNotEmpty() } ?: return
        if (AppState.token == null || exempt || job?.isActive == true) return
        val now = System.currentTimeMillis()
        val f = follow
        if (f != null && now - f.checked < (if (force) 1_000L else 5_000L)) return
        follow = Follow(f?.following, f?.at, now)
        val channel = client.channel.lowercase()
        job = scope.launch {
            val broadcaster = client.roomId ?: Moderation.userId(channel)
            val r = if (broadcaster != null) followedAt(me, broadcaster) else null
            follow = Follow(r?.first, r?.second, System.currentTimeMillis())
        }
    }

    /** (suit ?, date du follow) ; null si Twitch ne répond pas. */
    private suspend fun followedAt(userId: String, broadcasterId: String): Pair<Boolean, Long?>? {
        val r = Auth.helix("https://api.twitch.tv/helix/channels/followed?user_id=${Http.encode(userId)}" +
                           "&broadcaster_id=${Http.encode(broadcasterId)}")
        val data = if (r != null && r.ok) parseJson(r.body)?.arr("data") else null
        if (data == null) {
            // Une ligne par chat : relue à chaque focus du champ.
            if (!warned) {
                warned = true
                Logger.warn("CHAT", "Date du follow indisponible", "#${client.channel} · " + (r?.let { "HTTP ${it.code}" } ?: "réseau"))
            }
            return null
        }
        val first = data.objects().firstOrNull()
        return Pair(first != null, Format.parseDate(first?.str("followed_at")))
    }

    /** Message parti : l'attente du mode lent commence. */
    internal fun noteSent() {
        val slow = client.modes.slowSeconds
        if (slow > 0 && !exempt) slowUntil = System.currentTimeMillis() + slow * 1000L
    }

    /** Message refusé par Twitch (`msgId` du NOTICE) : pas parti, pas
     *  d'attente du mode lent ; refusé pour le follow, il est relu. */
    internal fun onRejected(msgId: String) {
        slowUntil = 0L
        if (msgId.startsWith("msg_followersonly")) checkFollow(force = true)
    }

    /** « Suivre » de l'avis : sur le compte Twitch (session web, comme le
     *  bouton Suivre du lecteur) ; suivie à l'instant, le temps de follow
     *  exigé commence. `done` : vrai si Twitch l'a fait. */
    fun followNow(done: (Boolean) -> Unit) {
        if (followBusy) return
        val login = client.channel.lowercase()
        followBusy = true
        scope.launch {
            val id = client.roomId ?: TwitchFollow.status(login)?.second
            val refused = if (id != null) TwitchFollow.set(id, true) else ""
            followBusy = false
            if (refused == null) {
                val now = System.currentTimeMillis()
                follow = Follow(true, now, now)
                onFollowed?.invoke(login)
            }
            done(refused == null)
        }
    }
}
