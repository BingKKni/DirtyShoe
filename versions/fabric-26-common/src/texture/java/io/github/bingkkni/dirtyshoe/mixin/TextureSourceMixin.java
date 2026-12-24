package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.render.TextureManagerAccess;
import java.util.Map;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

// 为动态纹理版本提供无副作用的已加载贴图查询
@Mixin(TextureManager.class)
public abstract class TextureSourceMixin implements TextureManagerAccess {
    @Shadow
    @Final
    private Map<Identifier, AbstractTexture> byPath;

    // 直接从内部映射读取已加载贴图，不触发缺失占位纹理注册
    @Override
    public AbstractTexture dirtyshoe$getLoadedTexture(Identifier id) {
        return this.byPath.get(id);
    }
}
