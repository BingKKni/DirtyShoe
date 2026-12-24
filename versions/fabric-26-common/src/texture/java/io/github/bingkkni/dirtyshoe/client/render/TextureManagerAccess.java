package io.github.bingkkni.dirtyshoe.client.render;

import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;

// 由 TextureSourceMixin 实现在 TextureManager 上的查询接口，用于无副作用地读取已加载贴图
public interface TextureManagerAccess {
    // 按资源路径直接查询已注册加载的贴图实例，不触发缺省占位贴图注册
    AbstractTexture dirtyshoe$getLoadedTexture(Identifier id);
}
