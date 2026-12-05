package io.github.bingkkni.dirtyshoe.mixin;

import net.minecraft.client.renderer.texture.DownloadingTexture;
import net.minecraft.client.renderer.texture.NativeImage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(DownloadingTexture.class)
public interface DownloadingTextureInvoker {
    @Invoker("processLegacySkin")
    static NativeImage dirtyshoe$processLegacySkin(NativeImage image) {
        throw new AssertionError();
    }
}
