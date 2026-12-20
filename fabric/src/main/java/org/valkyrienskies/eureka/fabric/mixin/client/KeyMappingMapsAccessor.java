package org.valkyrienskies.eureka.fabric.mixin.client;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.List;
import java.util.Map;
import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** (0.1.4) The game's key-binding map, for CannonKeyYield. */
@Mixin(KeyMapping.class)
public interface KeyMappingMapsAccessor {

    /** The bindings each key presses: 1.21.11 keeps a list per key (1.21.1 kept one binding). */
    @Accessor("MAP")
    static Map<InputConstants.Key, List<KeyMapping>> vsEurekaMap() {
        throw new AssertionError();
    }
}
