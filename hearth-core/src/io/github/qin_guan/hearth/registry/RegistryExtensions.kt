package io.github.qin_guan.hearth.registry

import io.github.qin_guan.hearth.app.HearthApp
import io.github.qin_guan.hearth.entity.Entity
import io.github.qin_guan.hearth.protocol.Target

// Registry navigation from entities and apps. All of these read the latest snapshot.

/** This entity's registry record, or null if it is not registered. */
public val Entity.registration: EntityRegistration? get() = hearth.registry.entry(entityId)

/** The entity's own area, or else its device's. */
public val Entity.area: Area? get() = hearth.registry.areaOf(entityId)

/** The floor of [area]. */
public val Entity.floor: Floor? get() = hearth.registry.floorOf(entityId)

/** The device this entity belongs to. */
public val Entity.device: Device? get() = hearth.registry.deviceOf(entityId)

/** Labels attached to this entity. */
public val Entity.labels: List<Label> get() = hearth.registry.labelsOf(entityId)

/** The registries. */
public val HearthApp.registry: HaRegistry get() = hearth.registry

/** Entities assigned to the area, directly or through their device. */
public fun HearthApp.entitiesInArea(areaId: String): List<Entity> =
    entities(registry.entitiesInArea(areaId))

/** Entities in any area of the floor. */
public fun HearthApp.entitiesOnFloor(floorId: String): List<Entity> =
    entities(registry.entitiesOnFloor(floorId))

/** Entities belonging to the device. */
public fun HearthApp.entitiesOnDevice(deviceId: String): List<Entity> =
    entities(registry.entitiesOnDevice(deviceId))

/** Entities that carry the label themselves. */
public fun HearthApp.entitiesWithLabel(labelId: String): List<Entity> =
    entities(registry.entitiesWithLabel(labelId))

private fun HearthApp.entities(ids: List<String>): List<Entity> = ids.map(::entity)

/** A service-call target for everything in this area. */
public val Area.target: Target get() = Target.areas(id)

/** A service-call target for this device. */
public val Device.target: Target get() = Target.devices(id)

/** A service-call target for everything carrying this label. */
public val Label.target: Target get() = Target.labels(id)

/** A service-call target for everything on this floor. */
public val Floor.target: Target get() = Target.floors(id)
