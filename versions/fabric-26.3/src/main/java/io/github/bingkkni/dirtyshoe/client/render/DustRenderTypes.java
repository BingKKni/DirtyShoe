package io.github.bingkkni.dirtyshoe.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.LayeringTransform;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;

// MC 26.3 专用护甲灰尘渲染管线与模型提交适配层（适配 RenderPearl 管线 API 与强制实心模型阶段）
public final class DustRenderTypes {
    // 渲染管线标识、透明裁剪阈值与绘制提交顺序常量
    public static final class Const {
        public static final Identifier PIPELINE_ID = Identifier.parse("dirtyshoe:pipeline/armor_dust"); // 自定义渲染管线注册 ID
        public static final String RENDER_TYPE_NAME = "dirtyshoe_armor_dust"; // 渲染层名称
        public static final float ALPHA_CUTOUT = 0.001f; // 透明裁剪阈值，防止透明像素写入深度缓冲
        public static final int ARMOR_SUBMIT_ORDER = 20; // 护甲覆盖层提交顺序（确保晚于原版护甲绘制）

        private Const() {}
    }

    private static final RenderPipeline PIPELINE = RenderPipelines.register(buildPipeline());

    private DustRenderTypes() {}

    // 显式触发类静态初始化以在客户端启动阶段注册 RenderPearl 渲染管线
    public static void init() {}

    // 基于 26.3 的 WOLF_ARMOR_CRACKS 覆盖管线构造双面不剔除且带透明裁剪的灰尘管线
    private static RenderPipeline buildPipeline() {
        RenderPipeline base = RenderPipelines.WOLF_ARMOR_CRACKS;
        RenderPipeline.Builder builder = RenderPipeline.builder()
            .withLocation(Const.PIPELINE_ID)
            .withVertexShader(base.getShaders().get(ShaderType.VERTEX))
            .withFragmentShader(base.getShaders().get(ShaderType.FRAGMENT))
            .withShaderDefine("ALPHA_CUTOUT", Const.ALPHA_CUTOUT)
            .withCull(false)
            .withPolygonMode(base.getPolygonMode())
            .withPrimitiveTopology(base.getPrimitiveTopology())
            .withDepthStencilState(base.getDepthStencilState())
            .withPushConstantSize(base.pushConstantSize());
        var vertices = base.getVertexFormatBindings();
        var colors = base.getColorTargetStates();

        base.getShaderDefines().flags().forEach(builder::withShaderDefine);
        base.getBindGroupLayouts().forEach(builder::withBindGroupLayout);
        for (int i = 0; i < vertices.size(); i++) builder.withVertexBinding(i, vertices.get(i));
        for (int i = 0; i < colors.size(); i++) builder.withColorTargetState(i, colors.get(i));
        return builder.build();
    }

    // 构造 26.3 护甲灰尘 RenderType，启用 withForcedSolidModelPhase 保证与护甲本体同阶段正确深度叠加
    public static RenderType armor(Identifier texture) {
        return RenderType.create(
            Const.RENDER_TYPE_NAME,
            RenderSetup.builder(PIPELINE)
                .withTexture("Sampler0", texture)
                .useLightmap()
                .useOverlay()
                .setLayeringTransform(LayeringTransform.VIEW_OFFSET_Z_LAYERING)
                .withForcedSolidModelPhase()
                .sortOnUpload()
                .createRenderSetup()
        );
    }

    // 按 MC 26.3 精简后的 submitModel 签名向节点收集器提交护甲灰尘覆盖模型
    public static <S> void submitArmorModel(
        SubmitNodeCollector collector,
        Model<? super S> model,
        S state,
        PoseStack pose,
        RenderType renderType,
        int light
    ) {
        collector.order(Const.ARMOR_SUBMIT_ORDER).submitModel(
            model, state, pose, renderType, light, OverlayTexture.NO_OVERLAY, -1, null, 0
        );
    }
}
