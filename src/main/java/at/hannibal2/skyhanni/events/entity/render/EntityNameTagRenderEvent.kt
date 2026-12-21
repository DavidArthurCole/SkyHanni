package at.hannibal2.skyhanni.events.entity.render

import at.hannibal2.skyhanni.events.entity.SkyHanniEntityEvent
import at.hannibal2.skyhanni.skyhannimodule.PrimaryFunction
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.Entity

/** Fired before an entity name tag renders. Set [chatComponent] to change the shown text. */
@PrimaryFunction("onEntityNameTagRender")
class EntityNameTagRenderEvent<T : Entity>(
    entity: T,
    var chatComponent: Component,
) : SkyHanniEntityEvent<T>(entity)
