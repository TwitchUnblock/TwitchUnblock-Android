package com.mxfia19.twitchunblock.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.mxfia19.twitchunblock.chat.ChatClient
import com.mxfia19.twitchunblock.chat.SharedChat
import com.mxfia19.twitchunblock.core.AppState
import com.mxfia19.twitchunblock.core.TwitchStream

// Chat partagé de Twitch (SharedChat.kt) dans l'interface : bandeau au-dessus
// du chat, chaîne d'origine devant un message venu d'ailleurs, « X et Y » sur
// les cartes des directs d'une même session. Comme l'iPhone et le site.

/** « Depuis le chat de X » (chaîne d'origine d'un message). */
fun sharedChatFrom(roomId: String): String =
    AppState.t("shared_chat_from").replace("{c}", SharedChat.name(roomId) ?: "…")

/** Image de la chaîne d'origine d'un message (devant ses badges) ; la
 *  première lettre de son nom tant que l'image n'est pas là. */
@Composable
fun SharedChatAvatar(roomId: String, modifier: Modifier = Modifier) {
    val channel = SharedChat.channels[roomId]
    val label = sharedChatFrom(roomId)
    Box(modifier.clip(CircleShape).background(TU.surfaceHi).semantics { contentDescription = label },
        contentAlignment = Alignment.Center) {
        val avatar = channel?.avatar
        if (avatar != null) {
            AsyncImage(model = avatar, contentDescription = null, modifier = Modifier.matchParentSize())
        } else {
            Text(channel?.name?.take(1)?.uppercase() ?: "•", color = TU.text, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** Bandeau discret au-dessus des messages pendant une session de chat
 *  partagé : les images et les noms des autres chaînes. `translucent` :
 *  chat posé sur l'image. `fontSize` : plus grand sur la TV. */
@Composable
fun SharedChatBanner(client: ChatClient, translucent: Boolean = false, fontSize: Int = 12) {
    val others = client.sharedWith.mapNotNull { SharedChat.channels[it] }
    if (others.isEmpty()) return
    val names = others.joinToString(", ") { it.name }
    Row(Modifier.fillMaxWidth().background(if (translucent) Color.Black.copy(alpha = 0.35f) else TU.surface)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        AvatarStack(others.take(3).map { it.id }, (fontSize + 6).dp)
        Spacer(Modifier.width(8.dp))
        Text(AppState.t("shared_chat_with").replace("{c}", names), color = if (translucent) Color.White else TU.muted,
             fontSize = fontSize.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Images des chaînes, un peu superposées. */
@Composable
private fun AvatarStack(ids: List<String>, size: Dp) {
    Box {
        ids.forEachIndexed { i, id ->
            SharedChatAvatar(id, Modifier.offset(x = size * 0.7f * i).size(size))
        }
        Spacer(Modifier.width(size + size * 0.7f * (ids.size - 1)))
    }
}

/** Fiche d'une personne ouverte depuis un message venu d'une autre chaîne :
 *  « Depuis le chat de X », sa page au toucher (hors multi-live). */
@Composable
fun SharedChatOrigin(roomId: String, modifier: Modifier = Modifier, onOpenChannel: ((String) -> Unit)? = null) {
    val login = SharedChat.channels[roomId]?.login
    Row(modifier.then(if (onOpenChannel != null && login != null) Modifier.clickable { onOpenChannel(login) } else Modifier),
        verticalAlignment = Alignment.CenterVertically) {
        SharedChatAvatar(roomId, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(sharedChatFrom(roomId), color = TU.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Nom de la chaîne sur la carte d'un direct : « X et Y » (ou « X et 2
 *  autres ») quand elle est en chat partagé, sinon son nom. */
@Composable
fun collabName(stream: TwitchStream): String {
    LaunchedEffect(stream.id) { SharedChat.requestPartners(stream.id) }
    return SharedChat.collabLabel(stream.name, SharedChat.partners(stream.id).map { it.name })
}
