package dev.delicate.event.events

import net.minecraft.client.Minecraft

class TickEvent(
    val mc: Minecraft,
)

class ClientTickEvent(
    val mc: Minecraft,
)

/** Start of the client tick, before input and the movement packet. */
class PreTickEvent(
    val mc: Minecraft,
)
