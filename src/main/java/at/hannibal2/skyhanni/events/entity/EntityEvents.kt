package at.hannibal2.skyhanni.events.entity

import at.hannibal2.skyhanni.api.event.GenericSkyHanniEvent
import at.hannibal2.skyhanni.data.InteractClickType
import at.hannibal2.skyhanni.events.WorldClickEvent
import at.hannibal2.skyhanni.features.slayer.SlayerType
import at.hannibal2.skyhanni.skyhannimodule.PrimaryFunction
import at.hannibal2.skyhanni.utils.LorenzVec
import at.hannibal2.skyhanni.utils.SafeItemStack
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity

/** Base for events about one entity. The entity class is the generic filter type for listeners. */
abstract class SkyHanniEntityEvent<T : Entity>(val entity: T) : GenericSkyHanniEvent<T>(entity.javaClass)

/** Base for events about one living entity. */
abstract class SkyHanniLivingEntityEvent<L : LivingEntity>(entity: L) : SkyHanniEntityEvent<L>(entity)

/** Fired on the main thread when an entity is added to the client world, from a mixin into `ClientLevel.addEntity`. */
@PrimaryFunction("onEntityEnterWorld")
class EntityEnterWorldEvent<T : Entity>(
    entity: T,
) : SkyHanniEntityEvent<T>(entity)

/** Fired on the main thread when an entity is removed from the client world, for any removal reason. Not a death detection. */
@PrimaryFunction("onEntityLeaveWorld")
class EntityLeaveWorldEvent<T : Entity>(
    entity: T,
) : SkyHanniEntityEvent<T>(entity)

@PrimaryFunction("onEntityHurt")
class EntityHurtEvent<T : Entity>(
    entity: T,
    val source: DamageSource,
    val amount: Float,
) : SkyHanniEntityEvent<T>(entity)

/** Fired on the main thread after vanilla handled a damage event packet for an entity. */
@PrimaryFunction("onEntityDamage")
class EntityDamageEvent<T : Entity>(
    entity: T,
    val source: DamageSource,
) : SkyHanniEntityEvent<T>(entity)

/** Fired on the main thread after vanilla handled an entity event packet. [status] is a constant of the vanilla EntityEvent class. */
@PrimaryFunction("onEntityStatus")
class EntityStatusEvent<T : Entity>(
    entity: T,
    val status: Byte,
) : SkyHanniEntityEvent<T>(entity)

@PrimaryFunction("onEntityDeath")
open class EntityDeathEvent<T : LivingEntity>(
    entity: T,
) : SkyHanniLivingEntityEvent<T>(entity)

/** Fired when a slayer boss despawns at zero health, including bosses owned by other players. */
@PrimaryFunction("onSlayerEntityDeath")
class SlayerEntityDeathEvent(
    entity: LivingEntity,
    val slayerType: SlayerType,
    val tier: Int,
    val owner: String?,
) : EntityDeathEvent<LivingEntity>(entity)

/** Fired each tick in which an entity moved. [distance] is the length from [oldLocation] to [newLocation]. */
@PrimaryFunction("onEntityMove")
class EntityMoveEvent<T : LivingEntity>(
    entity: T,
    val oldLocation: LorenzVec,
    val newLocation: LorenzVec,
    val distance: Double,
) : SkyHanniLivingEntityEvent<T>(entity)

/** Fired when the player clicks on an entity in the world. The held item is null for an empty hand. */
@PrimaryFunction("onEntityClick")
class EntityClickEvent(
    clickType: InteractClickType,
    val action: ActionType,
    val entity: Entity,
    itemInHand: SafeItemStack?,
) : WorldClickEvent(itemInHand, clickType) {
    enum class ActionType {
        INTERACT,
        ATTACK,
        INTERACT_AT,
    }
}
