package at.hannibal2.skyhanni.events

import at.hannibal2.skyhanni.events.entity.EntitySyncedDataUpdateEvent

@Deprecated("Use EntitySyncedDataUpdateEvent instead", ReplaceWith("EntitySyncedDataUpdateEvent"))
typealias DataWatcherUpdatedEvent<T> = EntitySyncedDataUpdateEvent<T>
