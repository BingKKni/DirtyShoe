package io.github.bingkkni.dirtyshoe.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;

// 26.4 使用原版带深度偏移的半透明护甲管线，避免重复注册管线变体
public final class DustRenderTypes {
    // 灰尘绘制顺序常量
    public static final class Const {
        public static final int ARMOR_SUBMIT_ORDER = 20; // 晚于护甲主体提交覆盖层

        private Const() {}
    }

    private DustRenderTypes() {}

    // 管线由原版在渲染阶段提供，客户端初始化时无需额外注册
    public static void init() {}

    // 使用与原版护甲同阶段绘制的半透明覆盖层
    public static RenderType armor(Identifier texture) {
        return RenderTypes.wolfArmorCracks(texture);
    }

    // 在原版护甲层之后提交双腿的灰尘模型快照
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
