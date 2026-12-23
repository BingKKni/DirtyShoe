package io.github.bingkkni.dirtyshoe.client.render;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

// Forge 1.20.1 护甲灰尘覆盖层专用半透明 RenderType 工厂（继承 RenderType 以访问受保护状态分片常量）
public final class DustRenderTypes extends RenderType {
    // 渲染层名称与顶点缓冲区初始大小常量
    public static final class Const {
        public static final String RENDER_TYPE_NAME = "dirtyshoe_armor_dust"; // 护甲灰尘渲染层名称
        public static final int BUFFER_SIZE = 256; // 渲染缓冲初始字节容量

        private Const() {}
    }

    // 私有占位构造，本类仅作为受保护常量访问器与工厂使用
    private DustRenderTypes(
        String name,
        VertexFormat format,
        VertexFormat.Mode mode,
        int bufferSize,
        boolean affectsCrumbling,
        boolean sortOnUpload,
        Runnable setup,
        Runnable clear
    ) {
        super(name, format, mode, bufferSize, affectsCrumbling, sortOnUpload, setup, clear);
    }

    // 构造只写颜色不写深度、关闭背面剔除并开启视图 Z 偏移的半透明护甲叠加 RenderType
    public static RenderType armor(ResourceLocation texture) {
        // 使用 COLOR_WRITE 防止透明灰尘覆盖层破坏深度缓冲，VIEW_OFFSET_Z_LAYERING 防止与护甲共面闪烁
        CompositeState state = CompositeState.builder()
            .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_SHADER)
            .setTextureState(new TextureStateShard(texture, false, false))
            .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
            .setCullState(NO_CULL)
            .setLightmapState(LIGHTMAP)
            .setOverlayState(OVERLAY)
            .setWriteMaskState(COLOR_WRITE)
            .setLayeringState(VIEW_OFFSET_Z_LAYERING)
            .createCompositeState(false);

        return create(
            Const.RENDER_TYPE_NAME,
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            Const.BUFFER_SIZE,
            false,
            true,
            state
        );
    }
}
