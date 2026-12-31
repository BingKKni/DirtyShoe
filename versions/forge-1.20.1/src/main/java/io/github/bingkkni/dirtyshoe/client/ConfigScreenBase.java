package io.github.bingkkni.dirtyshoe.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

// 对接本代客户端入口与维度标识
abstract class ConfigScreenBase extends ConfigTabScreen {
    final GroundRules rules = DirtyShoeClient.configRules();

    // 标题由共用配置界面提供
    ConfigScreenBase(Component title) {
        super(title);
    }

    // 每次读取当前会话，避免跨连接保留旧引擎
    DirtyShoeEngine engine() {
        return DirtyShoeClient.engine();
    }

    // 无世界时隐藏维度快捷操作
    String currentDimension() {
        return minecraft.level == null ? null : minecraft.level.dimension().location().toString();
    }

    // 此版本要求界面主动绘制背景
    @Override
    public void render(GuiGraphics graphics, int x, int y, float delta) {
        renderBackground(graphics);
        super.render(graphics, x, y, delta);
    }

    // 返回原模组列表
    void restore(Screen parent) {
        minecraft.setScreen(parent);
    }
}
