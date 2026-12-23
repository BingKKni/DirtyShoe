package io.github.bingkkni.dirtyshoe.mixin;

import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

// 暴露 1.21.11 中包私有/受保护的 RenderType.create 工厂方法供 DustRenderTypes 构造护甲叠加渲染层
@Mixin(RenderType.class)
public interface RenderTypeAccess {
    // 创建绑定自定义 RenderSetup 的 RenderType 实例
    @Invoker("create")
    static RenderType dirtyshoe$create(String name, RenderSetup setup) {
        throw new AssertionError();
    }
}
