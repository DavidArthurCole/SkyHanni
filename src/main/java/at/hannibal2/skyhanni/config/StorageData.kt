package at.hannibal2.skyhanni.config

import at.hannibal2.skyhanni.data.model.SkyHanniInventoryContainer
import com.google.gson.annotations.Expose
import java.util.NavigableMap
import java.util.TreeMap
import java.util.UUID

class StorageData : PlayerKeyedStorage<StorageData.PlayerSpecific, StorageData.ProfileSpecific> {
    @Expose
    override val players: MutableMap<UUID, PlayerSpecific> = mutableMapOf()

    class PlayerSpecific : ProfileKeyedStorage<ProfileSpecific> {
        @Expose
        override val profiles: MutableMap<String, ProfileSpecific> = mutableMapOf()
    }

    class ProfileSpecific {
        @Expose
        val data: NavigableMap<String, SkyHanniInventoryContainer> = TreeMap()
    }
}
