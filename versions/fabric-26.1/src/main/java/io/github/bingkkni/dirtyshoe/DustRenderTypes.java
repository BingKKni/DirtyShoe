package io.github.bingkkni.dirtyshoe;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.LayeringTransform;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;

final class DustRenderTypes {
    private static final RenderPipeline PIPELINE = RenderPipelines.register(pipeline());
    static void init() {}
    private static RenderPipeline pipeline() {
        RenderPipeline base = RenderPipelines.ARMOR_TRANSLUCENT;
        var builder = RenderPipeline.builder().withLocation(Identifier.parse("dirtyshoe:pipeline/armor_dust"))
            .withVertexShader(base.getVertexShader()).withFragmentShader(base.getFragmentShader())
            .withShaderDefine("ALPHA_CUTOUT", .001f)
            .withCull(base.isCull()).withPolygonMode(base.getPolygonMode())
            .withVertexFormat(base.getVertexFormat(), base.getVertexFormatMode())
            .withColorTargetState(base.getColorTargetState())
            .withDepthStencilState(base.getDepthStencilState());
        base.getShaderDefines().flags().forEach(builder::withShaderDefine);
        base.getSamplers().forEach(builder::withSampler);
        base.getUniforms().forEach(u -> {
            if (u.textureFormat() != null) builder.withUniform(u.name(), u.type(), u.textureFormat());
            else builder.withUniform(u.name(), u.type());
        });
        return builder.build();
    }
    static RenderType armor(Identifier texture) {
        return RenderType.create("dirtyshoe_armor_dust", RenderSetup.builder(PIPELINE)
            .withTexture("Sampler0", texture).useLightmap().useOverlay()
            .setLayeringTransform(LayeringTransform.VIEW_OFFSET_Z_LAYERING)
            .sortOnUpload().createRenderSetup());
    }
}
