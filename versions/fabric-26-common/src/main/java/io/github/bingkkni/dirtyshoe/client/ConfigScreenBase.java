package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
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
        return minecraft.level == null ? null : minecraft.level.dimension().identifier().toString();
    }

    // 复用本代界面切换入口
    void restore(Screen parent) {
        CommandScreen.restore(parent);
    }
}
