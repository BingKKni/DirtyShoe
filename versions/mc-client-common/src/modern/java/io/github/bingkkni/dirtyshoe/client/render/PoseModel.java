package io.github.bingkkni.dirtyshoe.client.render;

import io.github.bingkkni.dirtyshoe.mixin.ModelPartAccess;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.renderer.rendertype.RenderTypes;

// 在提交时求出当前玩家的双腿姿态，延迟绘制只修改独立的骨骼树
final class PoseModel extends Model<PoseModel.PartSnapshot> {
    // 保存动画可能修改的骨骼状态，原版 storePose 不记录缩放
    record PartSnapshot(PartPose pose, PartPose initial, boolean visible, boolean skip, PartSnapshot[] children) {
        // 仅腿部根节点外扩，保存共享模型和子节点时不改变缩放
        static PartSnapshot capture(ModelPart part, boolean expand, PartSnapshot[] children) {
            // 将防共面外扩直接合入快照，避免影响原版护甲
            PartPose pose = new PartPose(part.x, part.y, part.z, part.xRot, part.yRot, part.zRot,
                expand ? part.xScale * DirtyTextures.Const.ARMOR_SCALE_XZ : part.xScale,
                expand ? part.yScale * DirtyTextures.Const.ARMOR_SCALE_Y : part.yScale,
                expand ? part.zScale * DirtyTextures.Const.ARMOR_SCALE_XZ : part.zScale);

            return new PartSnapshot(pose, part.getInitialPose(), part.visible, part.skipDraw, children);
        }

        // 还原初始姿态、当前变换和独立绘制开关
        void apply(ModelPart part) {
            part.setInitialPose(initial);
            part.loadPose(pose);
            part.visible = visible;
            part.skipDraw = skip;
        }
    }

    private final ModelPart[] source;
    private final ModelPart[] target;

    // 按同一遍历顺序绑定原版部件与独立的绘制副本
    PoseModel(ModelPart part, ModelPart copy) {
        super(copy, RenderTypes::entityTranslucent);
        source = part.getAllParts().toArray(ModelPart[]::new);
        target = allParts().toArray(ModelPart[]::new);
    }

    // 首次遇到护甲模型时按腿部纹理顺序创建副本
    static PoseModel[] legs(HumanoidModel<?> model) {
        return new PoseModel[]{new PoseModel(model.rightLeg, copy(model.rightLeg)), new PoseModel(model.leftLeg, copy(model.leftLeg))};
    }

    // 复用只读几何体并保留所有子节点
    private static ModelPart copy(ModelPart part) {
        ModelPartAccess access = (ModelPartAccess) (Object) part;
        Map<String, ModelPart> children = new LinkedHashMap<>();

        for (var entry : access.dirtyshoe$children().entrySet()) children.put(entry.getKey(), copy(entry.getValue()));
        return new ModelPart(access.dirtyshoe$cubes(), children);
    }

    // 原版到绘制阶段才计算动画，必须用同一提交的状态计算一次并同时截取双腿
    static <S> PartSnapshot[] capture(Model<S> model, S state, PoseModel[] legs) {
        List<ModelPart> parts = model.allParts();
        PartSnapshot[] saved = new PartSnapshot[parts.size()];

        // 动画会重置整个模型，不能只备份腿部或用默认姿态代替原值
        for (int i = 0; i < parts.size(); i++) saved[i] = PartSnapshot.capture(parts.get(i), false, null);
        try {
            model.setupAnim(state);
            return new PartSnapshot[]{legs[0].snapshot(), legs[1].snapshot()};
        } finally {
            for (int i = 0; i < parts.size(); i++) saved[i].apply(parts.get(i));
        }
    }

    // 扁平捕获全部后代，普通单骨骼不分配额外数组
    private PartSnapshot snapshot() {
        PartSnapshot[] children = source.length == 1 ? null : new PartSnapshot[source.length - 1];

        // 后代数组不含根节点，索引相对源数组前移
        for (int i = 1; i < source.length; i++) children[i - 1] = PartSnapshot.capture(source[i], false, null);
        return PartSnapshot.capture(source[0], true, children);
    }

    // 实际绘制时将提交时的姿态应用到副本
    @Override
    public void setupAnim(PartSnapshot snapshot) {
        snapshot.apply(target[0]);
        // 恢复子节点在扁平姿态树中的对应位置
        for (int i = 1; i < target.length; i++) snapshot.children()[i - 1].apply(target[i]);
    }
}
