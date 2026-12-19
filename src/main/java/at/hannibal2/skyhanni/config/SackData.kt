package at.hannibal2.skyhanni.config

import at.hannibal2.skyhanni.data.SackItem
import at.hannibal2.skyhanni.utils.NeuInternalName
import com.google.gson.annotations.Expose
import java.util.UUID

class SackData : PlayerKeyedStorage<SackData.PlayerSpecific, SackData.ProfileSpecific> {
    @Expose
    override val players: MutableMap<UUID, PlayerSpecific> = mutableMapOf()

    class PlayerSpecific : ProfileKeyedStorage<ProfileSpecific> {
        @Expose
        override val profiles: MutableMap<String, ProfileSpecific> = mutableMapOf()
    }

    class ProfileSpecific {
        @Expose
        var sackContents: Map<NeuInternalName, SackItem> = emptyMap()
    }
}
