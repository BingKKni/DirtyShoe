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
            .withPrimitiveTopology(base.getPrimitiveTopology()).withDepthStencilState(base.getDepthStencilState());
        base.getShaderDefines().flags().forEach(builder::withShaderDefine);
        base.getBindGroupLayouts().forEach(builder::withBindGroupLayout);
        var vertices = base.getVertexFormatBindings();
        for (int i = 0; i < vertices.length; i++) builder.withVertexBinding(i, vertices[i]);
        var colors = base.getColorTargetStates();
        for (int i = 0; i < colors.length; i++) builder.withColorTargetState(i, colors[i]);
        return builder.build();
    }
    static RenderType armor(Identifier texture) {
        return RenderType.create("dirtyshoe_armor_dust", RenderSetup.builder(PIPELINE)
            .withTexture("Sampler0", texture).useLightmap().useOverlay()
            .setLayeringTransform(LayeringTransform.VIEW_OFFSET_Z_LAYERING)
            .sortOnUpload().createRenderSetup());
    }
}
