package dev.delicate.event.events

import net.minecraft.world.level.chunk.LevelChunk

class ChunkLoadEvent(
    val chunk: LevelChunk,
)

class ChunkUnloadEvent(
    val chunk: LevelChunk,
)
