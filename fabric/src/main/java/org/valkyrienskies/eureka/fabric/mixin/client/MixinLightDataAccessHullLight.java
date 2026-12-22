package org.valkyrienskies.eureka.fabric.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.valkyrienskies.eureka.fabric.client.HullLightLevelDuck;
import org.valkyrienskies.eureka.fabric.client.ShaderFogHullLight;

/**
 * (0.1.5) The hull light ({@link ShaderFogHullLight}): under a shaderpack, a dived sub's blocks are meshed with the
 * sea's sky light on the faces that look out into the sea, instead of her shipyard's open sky.
 *
 * <p>Sodium's {@code LightDataAccess.compute(int, int, int)} is where all of Sodium's mesh lighting is worked out: a
 * cell's block light, sky light, emission, shade and flags packed into one int, which its caches keep for the rest of
 * the build (a 0 there means "not worked out yet"). Its flat and smooth light pipelines and its block contexts all read
 * cells through it, and no subclass overrides it. On 1.21.11 a ship's blocks come here too: VS2 meshes them itself, on
 * the render thread, through the Fabric renderer, which is Sodium's ({@code NonTerrainBlockRenderContext}, its cells in
 * a {@code SingleBlockLightDataCache} begun afresh for every block). The return value is taken here and, for a cell in a
 * registered sub's chunk claim, its sky light (bits 4 to 7) lowered to her level; the shade bits stay set, so the word
 * is never the caches' 0. Sodium's build threads come by as well, for the world's terrain, so it reads nothing but the
 * level the cell was read from and one volatile snapshot: with no sub registered it is one field read. A cell has one
 * word for all its faces, so a fixture between her dry air and the sea keeps its own here and has its faces decided one
 * by one as they are meshed ({@code MixinNonTerrainBlockRenderContextHullLight}).
 *
 * <p>No Sodium class is named in code, so the target may be missing: it is a string, {@code @Pseudo} lets it be, and
 * {@code remap = false} because Sodium is not obfuscated ({@code compute(III)I} has no Minecraft type in it, so the one
 * name holds in development and in production). {@code require = 0}: a Sodium without it leaves her meshes as they are,
 * which the hull light notices (a sub registered and no cell ever lowered) and reports. The level comes through
 * {@link HullLightLevelDuck}, which Sodium's own {@code getLevel()} implements; a {@code @Shadow} of its field would
 * stop the game launching on a Sodium that renamed it, where the duck only turns the hull light off. Verified against
 * Sodium 0.8.11 (what this compiles against) and 0.8.12 with javap: {@code protected int compute(int, int, int)} with
 * one {@code ireturn}, {@code public class_1920 getLevel()}, and the packing ({@code packSL}: {@code (v & 15) << 4};
 * {@code packAO}: {@code ((int) (ao * 4096) & 65535) << 12}).
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.model.light.data.LightDataAccess", remap = false)
public abstract class MixinLightDataAccessHullLight implements HullLightLevelDuck {

    @ModifyReturnValue(method = "compute(III)I", at = @At("RETURN"), require = 0)
    private int vs_eureka$hullLight(final int original, final int x, final int y, final int z) {
        return ShaderFogHullLight.light(original, this, x, y, z);
    }
}
