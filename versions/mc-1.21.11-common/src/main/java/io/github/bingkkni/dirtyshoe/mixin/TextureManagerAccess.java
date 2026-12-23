package io.github.bingkkni.dirtyshoe.mixin;

import java.util.Map;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// 暴露 TextureManager 内部已加载贴图映射表，避免按路径查询时误触发空贴图注册
@Mixin(TextureManager.class)
public interface TextureManagerAccess {
    // 获取当前已加载的贴图路径与实例映射表
    @Accessor("byPath")
    Map<Identifier, AbstractTexture> dirtyshoe$byPath();
}
