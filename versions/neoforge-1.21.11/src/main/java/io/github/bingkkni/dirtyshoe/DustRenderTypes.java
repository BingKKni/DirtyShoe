package io.github.bingkkni.dirtyshoe;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import io.github.bingkkni.dirtyshoe.mixin.RenderTypeAccess;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.LayeringTransform;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;

final class DustRenderTypes {
    static final RenderPipeline PIPELINE = pipeline();
    private static RenderPipeline pipeline() {
        RenderPipeline base = RenderPipelines.ARMOR_TRANSLUCENT;
        var builder = RenderPipeline.builder().withLocation(Identifier.parse("dirtyshoe:pipeline/armor_dust"))
            .withVertexShader(base.getVertexShader()).withFragmentShader(base.getFragmentShader())
            .withShaderDefine("ALPHA_CUTOUT", .001f)
            .withCull(base.isCull()).withPolygonMode(base.getPolygonMode())
            .withDepthTestFunction(base.getDepthTestFunction())
            .withColorWrite(base.isWriteColor(), base.isWriteAlpha())
            .withDepthWrite(base.isWriteDepth())
            .withColorLogic(base.getColorLogic())
            .withDepthBias(base.getDepthBiasScaleFactor(), base.getDepthBiasConstant())
            .withVertexFormat(base.getVertexFormat(), base.getVertexFormatMode());
        base.getBlendFunction().ifPresentOrElse(builder::withBlend, builder::withoutBlend);
        base.getShaderDefines().values().forEach((k, v) -> {
            if (!"ALPHA_CUTOUT".equals(k)) {
                try { builder.withShaderDefine(k, Integer.parseInt(v)); }
                catch (NumberFormatException ex) {
                    try { builder.withShaderDefine(k, Float.parseFloat(v)); }
                    catch (NumberFormatException ignored) {}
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
    static RenderType armor(Identifier texture) {
        return RenderTypeAccess.dirtyshoe$create("dirtyshoe_armor_dust", RenderSetup.builder(PIPELINE)
            .withTexture("Sampler0", texture).useLightmap().useOverlay()
            .setLayeringTransform(LayeringTransform.VIEW_OFFSET_Z_LAYERING)
            .sortOnUpload().createRenderSetup());
    }
}
