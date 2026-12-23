package dev.delicate.friend

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import java.util.UUID

/** One friend list for every config profile, kept in its own file: loading a profile never changes who is a friend. */
object FriendManager {
    private val friends = PlayerList("friends.json", "Friends")

    fun all(): List<FriendEntry> = friends.all()

    /** Lists [uuid] as a friend, taking them off the enemy list: nobody is both. True when they were not a friend before. */
    fun add(
        uuid: UUID,
        lastName: String,
    ): Boolean {
        EnemyManager.remove(uuid)
        return friends.add(uuid, lastName)
    }

    fun remove(uuid: UUID): Boolean = friends.remove(uuid)

    fun removeByName(name: String): Boolean {
        val entry = findByName(name) ?: return false
        return remove(entry.uuid)
    }

    fun findByName(name: String): FriendEntry? = friends.findByName(name)

    fun isFriend(uuid: UUID): Boolean = uuid in friends

    fun clear() = friends.clear()

    /**
     * Reads the friend list. If it is missing or unreadable it is rebuilt by merging the lists config profiles used to
     * carry; a damaged file is copied aside first.
     */
    fun load(legacy: () -> List<JsonElement?>) = friends.load(legacy)

    fun toJson(): JsonArray = friends.toJson()
}
