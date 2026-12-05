package at.hannibal2.skyhanni.mixins.hooks

import at.hannibal2.skyhanni.features.misc.HideArmor
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.player.Player

fun shouldHideArmor(): Boolean = getEntity()?.let {
    it is Player && HideArmor.shouldHideArmor(it)
} ?: false

// This is bad, it should cause a build failure,
// and thus, a cache fallback.
val broken: Int = "x"

fun shouldHideSlot(slot: EquipmentSlot) = shouldHideArmor() && !(HideArmor.config.onlyHelmet && slot != EquipmentSlot.HEAD)

