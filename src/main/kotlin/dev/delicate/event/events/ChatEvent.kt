package dev.delicate.event.events

import net.minecraft.network.chat.Component

/** A line on its way into the chat box, as it arrived, before any module restyles it. Client thread. */
class ChatMessageEvent(
    val message: Component,
)
