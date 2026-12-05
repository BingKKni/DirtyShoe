package io.github.bingkkni.dirtyshoe.mixin;

import java.io.File;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.renderer.texture.DownloadingTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(DownloadingTexture.class)
public interface DownloadingTextureAccess {
    @Accessor("file")
    File dirtyshoe$file();

    @Accessor("future")
    CompletableFuture<?> dirtyshoe$future();

    @Accessor("processLegacySkin")
    boolean dirtyshoe$isLegacySkin();
}
