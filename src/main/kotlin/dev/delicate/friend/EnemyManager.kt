package dev.delicate.friend

import java.util.UUID

/** Players marked as enemies, shared by every config profile. A player is a friend or an enemy, never both. */
object EnemyManager {
    private val enemies = PlayerList("enemies.json", "Enemies")

    fun all(): List<FriendEntry> = enemies.all()

    /** Lists [uuid] as an enemy, taking them off the friend list. True when they were not an enemy before. */
    fun add(
        uuid: UUID,
        lastName: String,
    ): Boolean {
        FriendManager.remove(uuid)
        return enemies.add(uuid, lastName)
    }

    fun remove(uuid: UUID): Boolean = enemies.remove(uuid)

    fun removeByName(name: String): Boolean {
        val entry = findByName(name) ?: return false
        return remove(entry.uuid)
    }

    fun findByName(name: String): FriendEntry? = enemies.findByName(name)

    fun isEnemy(uuid: UUID): Boolean = uuid in enemies

    fun clear() = enemies.clear()

    fun load() = enemies.load()
}
