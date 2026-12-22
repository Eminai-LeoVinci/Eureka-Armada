package org.valkyrienskies.eureka.fabric.mixin.client;

import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * (0.1.5) Vanilla's lightmap texture, for the shader fog's glass redraw (ShaderFogGl), which lights her glass the way
 * vanilla's translucent terrain is lit. LightTexture keeps it private and binds it only through RenderSystem.
 */
@Mixin(LightTexture.class)
public interface LightTextureAccessor {

    @Accessor("lightTexture")
    DynamicTexture vsEurekaLightTexture();
}
