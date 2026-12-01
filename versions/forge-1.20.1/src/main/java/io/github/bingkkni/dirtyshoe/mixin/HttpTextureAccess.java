package io.github.bingkkni.dirtyshoe.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.HttpTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;
import java.io.File;

/** Accessors are SRG-remapped, unlike reflective Mojmap field-name strings. */
@Mixin(HttpTexture.class)
public interface HttpTextureAccess {
    @Accessor("file") File dirtyshoe$cacheFile();
    @Invoker("processLegacySkin") NativeImage dirtyshoe$processSkin(NativeImage image);
}
