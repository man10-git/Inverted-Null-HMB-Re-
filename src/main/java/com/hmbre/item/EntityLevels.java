package com.hmbre.item;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

/**
 * The level an entity is in, asked outside the item classes: some mods hand foreign swords a dummy
 * level by rewriting their {@code level()} calls and level arguments.
 */
final class EntityLevels {

    private EntityLevels() {}

    static Level of(Entity e) {
        return e.level();
    }
}
