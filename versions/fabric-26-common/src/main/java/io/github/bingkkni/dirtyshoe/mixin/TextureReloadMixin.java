package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.client.LocalEffects;
import io.github.bingkkni.dirtyshoe.client.render.TextureManagerAccess;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 为 TextureManager 提供无副作用的已加载贴图查询能力，并在资源重载完成后标记重建贴图缓存
@Mixin(TextureManager.class)
public abstract class TextureReloadMixin implements TextureManagerAccess {
    @Shadow
    @Final
    private Map<Identifier, AbstractTexture> byPath;

    // 直接从内部映射读取已加载贴图，不触发缺失占位纹理注册
    @Override
    public AbstractTexture dirtyshoe$getLoadedTexture(Identifier id) {
        return this.byPath.get(id);
    }

    // 资源包热重载 Future 完成后置位刷新标记，交由渲染主线程安全释放并重建贴图
    @Inject(method = "reload", at = @At("RETURN"))
    private void dirtyshoe$reload(CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        cir.getReturnValue().thenRun(() -> {
            DirtyShoeEngine engine = DirtyShoeClient.engine();

            LocalEffects.invalidateStyleCache();
            if (engine != null) {
                engine.rules.invalidateCache();
                engine.refreshTextures = true;
            }
        });
    }
}
