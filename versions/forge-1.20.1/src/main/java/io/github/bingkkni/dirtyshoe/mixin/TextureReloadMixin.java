package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.renderer.texture.TextureManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 注入资源纹理重载回调，在切换资源包后失效缓存并标记动态污渍贴图重建
@Mixin(TextureManager.class)
public abstract class TextureReloadMixin {
    // 重载完成回调只通知客户端主线程刷新资源
    @Inject(method = "reload", at = @At("RETURN"))
    private void dirtyshoe$reload(CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        cir.getReturnValue().thenRun(() -> {
            DirtyShoeEngine engine = DirtyShoeClient.engine();

            if (engine != null) {
                // 仅置位 volatile 标记，将实际 GL 纹理释放与重建延后至客户端主线程 tick
                engine.refreshTextures = true;
            }
        });
    }
}
