package io.github.bingkkni.dirtyshoe.client;

import java.util.List;
import net.minecraft.client.gui.components.tabs.GridLayoutTab;
import net.minecraft.client.gui.components.tabs.MenuTabBar;
import net.minecraft.client.gui.components.tabs.Tab;
import net.minecraft.client.gui.components.tabs.TabManager;
import net.minecraft.client.gui.components.tabs.TabNavigationBar;
import net.minecraft.network.chat.Component;

// 原版创建世界页的导航栏负责绘制分隔线与选中标记
final class ConfigTabs {
    private ConfigTabs() {}

    // 空布局仅负责选择，表单由共享界面按页创建
    static TabNavigationBar create(TabManager manager, int width, List<Component> titles, Tab[] tabs) {
        MenuTabBar.Builder builder = MenuTabBar.builder(manager, width);
        MenuTabBar bar;

        // 按标题顺序建立标签与表单页的对应关系
        for (int i = 0; i < titles.size(); i++) {
            tabs[i] = new GridLayoutTab();
            builder.addTab(titles.get(i), tabs[i]);
        }
        bar = builder.build();
        bar.arrangeElements(width);
        return bar;
    }
}
