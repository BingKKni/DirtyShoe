package com.terraformersmc.modmenu.api;

import net.minecraft.client.gui.screens.Screen;

// 与模组菜单的泛型界面工厂保持一致
@FunctionalInterface
public interface ConfigScreenFactory<S extends Screen> {
    // 从父界面创建配置页
    S create(Screen parent);
}
