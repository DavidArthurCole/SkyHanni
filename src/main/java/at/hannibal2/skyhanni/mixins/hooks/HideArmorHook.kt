package at.hannibal2.skyhanni.mixins.hooks

import at.hannibal2.skyhanni.features.misc.HideArmor
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.player.Player

fun shouldHideArmor(): Boolean = getEntity()?.let {
    it is Player && HideArmor.shouldHideArmor(it)
} ?: false

// Edit to a file so `compileKotlin` has to run
val constValX = "X"
val constValY = "Y"
val constValZ = "Z"

fun getConsts() = setOf(constValX, constValY, constValZ)

fun shouldHideSlot(slot: EquipmentSlot) = shouldHideArmor() && !(HideArmor.config.onlyHelmet && slot != EquipmentSlot.HEAD)

