package io.github.bingkkni.dirtyshoe.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

// 与原版点击命令执行成功后的界面切换保持一致
public final class CommandScreen {
    private CommandScreen() {}

    // 返回点击命令指定的界面
    public static void restore(Screen screen) {
        Minecraft.getInstance().gui.setScreen(screen);
    }
}
