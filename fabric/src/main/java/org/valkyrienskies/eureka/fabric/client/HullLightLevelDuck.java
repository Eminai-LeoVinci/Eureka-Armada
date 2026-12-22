package org.valkyrienskies.eureka.fabric.client;

import net.minecraft.world.level.BlockAndTintGetter;

/**
 * (0.1.5) The level a Sodium {@code LightDataAccess} reads its light from (during a section's build, that build's own
 * copy of the world, its {@code LevelSlice}), for the hull light ({@link ShaderFogHullLight}). Put on
 * {@code LightDataAccess} by {@link org.valkyrienskies.eureka.fabric.mixin.client.MixinLightDataAccessHullLight} with no
 * body of its own: Sodium's own public {@code getLevel()} is the implementation (javap-checked against Sodium 0.6.13:
 * {@code public net.minecraft.class_1920 getLevel()}, which is BlockAndTintGetter). A Sodium without it throws
 * AbstractMethodError at the call, which the hull light catches and turns itself off for.
 */
public interface HullLightLevelDuck {
    BlockAndTintGetter getLevel();
}
