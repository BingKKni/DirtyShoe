package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.client.LocalEffects;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.renderer.texture.TextureManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 资源重载完成后标记重建贴图缓存
@Mixin(TextureManager.class)
public abstract class TextureReloadMixin {
    // 资源包热重载 Future 完成后置位刷新标记，交由渲染主线程安全释放并重建贴图
    @Inject(method = "reload", at = @At("RETURN"))
    private void dirtyshoe$reload(CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        cir.getReturnValue().thenRun(() -> {
            DirtyShoeEngine engine = DirtyShoeClient.engine();

            LocalEffects.invalidateStyleCache();
            if (engine != null) engine.refreshTextures = true;
        });
    }
}
