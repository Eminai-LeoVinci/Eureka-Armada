package org.valkyrienskies.eureka.fabric.mixin.client;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.Map;
import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** (0.1.4) The game's two key-binding maps, for CannonKeyYield. */
@Mixin(KeyMapping.class)
public interface KeyMappingMapsAccessor {

    /** Every binding, by id. */
    @Accessor("ALL")
    static Map<String, KeyMapping> vsEurekaAll() {
        throw new AssertionError();
    }

    /** The one binding each key presses. */
    @Accessor("MAP")
    static Map<InputConstants.Key, KeyMapping> vsEurekaMap() {
        throw new AssertionError();
    }
}
