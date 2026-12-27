package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.client.LocalEffects;
import io.github.bingkkni.dirtyshoe.client.render.DirtyTextures;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 资源重载完成后标记重建贴图缓存
@Mixin(TextureManager.class)
public abstract class TextureReloadMixin implements DirtyTextures.RegisteredTextures {
    @Shadow
    @Final
    private Map<Identifier, ?> byPath;

    // 仅在客户端主线程检查绑定，不能让 getTexture 注册缺失纹理
    @Override
    public Object dirtyshoe$registeredTexture(Identifier id) {
        return byPath.get(id);
    }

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
