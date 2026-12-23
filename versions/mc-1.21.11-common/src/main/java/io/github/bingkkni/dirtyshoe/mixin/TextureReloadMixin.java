package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.ClientRuntime;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.client.LocalEffects;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.renderer.texture.TextureManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 监听资源包热重载完成事件，延迟通知渲染主线程重建全部皮肤、护甲和材质风格缓存
@Mixin(TextureManager.class)
public abstract class TextureReloadMixin {
    // 资源重载 Future 完成后置位刷新标记，避免在后台工作线程直接操作 OpenGL 显存贴图
    @Inject(method = "reload", at = @At("RETURN"))
    private void dirtyshoe$reload(CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        cir.getReturnValue().thenRun(() -> {
            DirtyShoeEngine engine = ClientRuntime.engine();

            LocalEffects.invalidateStyleCache();
            if (engine != null) {
                engine.rules.invalidateCache();
                engine.refreshTextures = true;
            }
        });
    }
}
