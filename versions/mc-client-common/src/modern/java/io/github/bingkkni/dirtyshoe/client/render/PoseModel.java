package io.github.bingkkni.dirtyshoe.client.render;

import io.github.bingkkni.dirtyshoe.mixin.ModelPartAccess;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.renderer.rendertype.RenderTypes;

// 延迟渲染仅修改独立的姿态树，避免覆盖原版或其他渲染层正在使用的模型
final class PoseModel extends Model<PoseModel.PartSnapshot> {
    // 每个骨骼显式保存缩放，原版姿态只记录位移与旋转
    record PartSnapshot(PartPose pose, float xScale, float yScale, float zScale,
                        boolean visible, boolean skip, PartSnapshot[] children) {
        // 仅根部件外扩，子节点沿用自身缩放并继承父级变换
        static PartSnapshot capture(ModelPart part, boolean root, PartSnapshot[] children) {
            // 将防共面外扩直接合入快照，绝不临时修改源骨骼
            return new PartSnapshot(part.storePose(),
                root ? part.xScale * DirtyTextures.Const.ARMOR_SCALE_XZ : part.xScale,
                root ? part.yScale * DirtyTextures.Const.ARMOR_SCALE_Y : part.yScale,
                root ? part.zScale * DirtyTextures.Const.ARMOR_SCALE_XZ : part.zScale,
                part.visible, part.skipDraw, children);
        }

        // 原版载入姿态会重置缩放，必须在其后显式还原
        void apply(ModelPart part) {
            part.loadPose(pose);
            part.xScale = xScale;
            part.yScale = yScale;
            part.zScale = zScale;
            part.visible = visible;
            part.skipDraw = skip;
        }
    }

    private final ModelPart[] source;
    private final ModelPart[] target;

    // 仅首次绑定模型时复制节点结构，按相同遍历顺序缓存源和目标
    PoseModel(ModelPart root) {
        super(copy(root), RenderTypes::entityTranslucent);
        source = root.getAllParts().toArray(ModelPart[]::new);
        target = allParts().toArray(ModelPart[]::new);
    }

    // 复用只读几何体并保留所有子节点
    private static ModelPart copy(ModelPart part) {
        ModelPartAccess access = (ModelPartAccess) (Object) part;
        Map<String, ModelPart> children = new LinkedHashMap<>();

        for (var entry : access.dirtyshoe$children().entrySet()) children.put(entry.getKey(), copy(entry.getValue()));
        return new ModelPart(access.dirtyshoe$cubes(), children);
    }

    // 扁平捕获全部后代，普通单骨骼不分配额外数组
    PartSnapshot snapshot() {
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
