package at.hannibal2.skyhanni.events.entity

import at.hannibal2.skyhanni.skyhannimodule.PrimaryFunction
import at.hannibal2.skyhanni.utils.SafeItemStack
import at.hannibal2.skyhanni.utils.StringUtils.removeColor
import at.hannibal2.skyhanni.utils.compat.formattedTextCompatLessResets
import net.minecraft.core.Holder
import net.minecraft.network.chat.Component
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.world.effect.MobEffect
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attribute

/** Fired on the main thread after a synced data packet was applied. Holds every sent entry, changed or not. */
@PrimaryFunction("onEntitySyncedDataUpdate")
class EntitySyncedDataUpdateEvent<T : Entity>(
    entity: T,
    val changes: List<Change>,
) : SkyHanniEntityEvent<T>(entity) {
    /** One sent entry: the value the entity held before the packet and the value the packet set. */
    class Change(val accessor: EntityDataAccessor<*>, val old: Any?, val value: Any?)
}

/** Fired when the custom name of an entity is updated. [newName] is null if the name was removed. */
@PrimaryFunction("onEntityNameUpdate")
class EntityCustomNameUpdateEvent<T : Entity>(
    entity: T,
    val newName: Component?,
) : SkyHanniEntityEvent<T>(entity) {
    @Deprecated("Use cleanName instead", ReplaceWith("cleanName"))
    val newNameFormatted = newName?.formattedTextCompatLessResets()
    val cleanName = newName?.string?.removeColor()
}

@PrimaryFunction("onEntityHealthUpdate")
class EntityHealthUpdateEvent(
    entity: LivingEntity,
    val health: Int,
) : SkyHanniLivingEntityEvent<LivingEntity>(entity)

@PrimaryFunction("onEntityMaxHealthUpdate")
class EntityMaxHealthUpdateEvent(
    entity: LivingEntity,
    val maxHealth: Int,
) : SkyHanniLivingEntityEvent<LivingEntity>(entity)

@PrimaryFunction("onEntityEquipmentUpdate")
class EntityEquipmentUpdateEvent<T : LivingEntity>(
    entity: T,
    val equipmentSlot: EquipmentSlot,
    val newItemStack: SafeItemStack?,
    val oldItemStack: SafeItemStack?,
) : SkyHanniLivingEntityEvent<T>(entity) {
    val isHead get() = equipmentSlot == HEAD
    val isChest get() = equipmentSlot == CHEST
    val isLeggings get() = equipmentSlot == LEGS
    val isFeet get() = equipmentSlot == FEET
    val isHand get() = equipmentSlot == MAINHAND
}

/** Fired on the main thread for each attribute an attributes packet set on an entity, changed or not. */
@PrimaryFunction("onEntityAttributeUpdate")
class EntityAttributeUpdateEvent<T : LivingEntity>(
    entity: T,
    val attribute: Holder<Attribute>,
    val oldBase: Double,
    val newBase: Double,
) : SkyHanniLivingEntityEvent<T>(entity)

/** Fired on the main thread after a mob effect packet added, replaced or removed an effect of an entity. */
@PrimaryFunction("onEntityEffectUpdate")
class EntityEffectUpdateEvent<T : LivingEntity>(
    entity: T,
    val effect: Holder<MobEffect>,
    val oldEffect: MobEffectInstance?,
) : SkyHanniLivingEntityEvent<T>(entity) {
    val newEffect: MobEffectInstance? = entity.getEffect(effect)
}

/** Fired on the main thread after a passengers packet was applied to a vehicle. */
@PrimaryFunction("onEntityPassengersUpdate")
class EntityPassengersUpdateEvent<T : Entity>(
    entity: T,
    val oldPassengers: List<Entity>,
    val newPassengers: List<Entity>,
) : SkyHanniEntityEvent<T>(entity)
