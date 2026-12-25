package io.github.bingkkni.dirtyshoe.mixin;

import java.util.List;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// 只读访问骨骼几何与子节点，供延迟绘制构造独立姿态树
@Mixin(ModelPart.class)
public interface ModelPartAccess {
    // 获取可共享的几何体列表
    @Accessor("cubes")
    List<ModelPart.Cube> dirtyshoe$cubes();

    // 获取原始子节点名称和遍历顺序
    @Accessor("children")
    Map<String, ModelPart> dirtyshoe$children();
}
