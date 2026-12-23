package io.github.bingkkni.dirtyshoe.client.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import io.github.bingkkni.dirtyshoe.mixin.RenderTypeAccess;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.LayeringTransform;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;

// 1.21.11 护甲灰尘覆盖层专用半透明渲染管线与 RenderType 工厂
public final class DustRenderTypes {
    // 渲染管线标识与透明裁剪阈值常量
    public static final class Const {
        public static final Identifier PIPELINE_ID = Identifier.parse("dirtyshoe:pipeline/armor_dust"); // 自定义渲染管线注册 ID
        public static final String RENDER_TYPE_NAME = "dirtyshoe_armor_dust"; // 渲染层名称
        public static final float ALPHA_CUTOUT = 0.001f; // 透明像素裁剪阈值，避免全透明像素写入深度缓冲

        private Const() {}
    }

    public static final RenderPipeline PIPELINE = buildPipeline();

    private DustRenderTypes() {}

    // 复制原版半透明护甲管线并附加微小 ALPHA_CUTOUT 宏，确保干净透明区域完全透出底层护甲
    private static RenderPipeline buildPipeline() {
        RenderPipeline base = RenderPipelines.ARMOR_TRANSLUCENT;
        RenderPipeline.Builder builder = RenderPipeline.builder()
            .withLocation(Const.PIPELINE_ID)
            .withVertexShader(base.getVertexShader())
            .withFragmentShader(base.getFragmentShader())
            .withShaderDefine("ALPHA_CUTOUT", Const.ALPHA_CUTOUT)
            .withCull(base.isCull())
            .withPolygonMode(base.getPolygonMode())
            .withDepthTestFunction(base.getDepthTestFunction())
            .withColorWrite(base.isWriteColor(), base.isWriteAlpha())
            .withDepthWrite(base.isWriteDepth())
            .withColorLogic(base.getColorLogic())
            .withDepthBias(base.getDepthBiasScaleFactor(), base.getDepthBiasConstant())
            .withVertexFormat(base.getVertexFormat(), base.getVertexFormatMode());

        base.getBlendFunction().ifPresentOrElse(builder::withBlend, builder::withoutBlend);
        // 继承基础管线除 ALPHA_CUTOUT 外的全部着色器数值宏
        base.getShaderDefines().values().forEach((k, v) -> {
            if (!"ALPHA_CUTOUT".equals(k)) {
                try {
                    builder.withShaderDefine(k, Integer.parseInt(v));
                } catch (NumberFormatException ex) {
                    try {
                        builder.withShaderDefine(k, Float.parseFloat(v));
                    } catch (NumberFormatException ignored) {}
                }
            }
        });
        base.getShaderDefines().flags().forEach(builder::withShaderDefine);
        base.getSamplers().forEach(builder::withSampler);
        base.getUniforms().forEach(u -> {
            if (u.textureFormat() != null) builder.withUniform(u.name(), u.type(), u.textureFormat());
            else builder.withUniform(u.name(), u.type());
        });
        return builder.build();
    }

    // 为指定动态灰尘贴图创建启用视图 Z 偏移与半透明排序的护甲叠加 RenderType
    public static RenderType armor(Identifier texture) {
        return RenderTypeAccess.dirtyshoe$create(
            Const.RENDER_TYPE_NAME,
            RenderSetup.builder(PIPELINE)
                .withTexture("Sampler0", texture)
                .useLightmap()
                .useOverlay()
                .setLayeringTransform(LayeringTransform.VIEW_OFFSET_Z_LAYERING)
                .sortOnUpload()
                .createRenderSetup()
        );
    }
}
