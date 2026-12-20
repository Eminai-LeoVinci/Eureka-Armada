package org.valkyrienskies.eureka.fabric.client.compat.controlify;

import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * (0.1.4) Gate for vs_eureka-controlify.mixins.json: its mixins go into Controlify's own classes, so they apply only
 * when Controlify is installed. Without it the config is skipped whole and Armada plays as before.
 *
 * Mixin loads this class itself, before the game: it may touch nothing but Fabric Loader, Mixin and ASM.
 */
public class ControlifyMixinPlugin implements IMixinConfigPlugin {

    private static final Logger LOGGER = LoggerFactory.getLogger("vs_eureka");

    private boolean controlify;

    @Override
    public void onLoad(String mixinPackage) {
        controlify = FabricLoader.getInstance().isModLoaded("controlify");
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return controlify;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    /** Proof in the log that the mixin went in; whether its hook found its spot shows on the first manned tick. */
    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        LOGGER.info("[vs_eureka] Controlify compat: {} applied to {}", mixinClassName, targetClassName);
    }
}
