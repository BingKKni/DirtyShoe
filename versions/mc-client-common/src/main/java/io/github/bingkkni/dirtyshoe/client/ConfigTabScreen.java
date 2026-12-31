package io.github.bingkkni.dirtyshoe.client;

import java.util.List;
import java.util.function.IntConsumer;
import net.minecraft.client.gui.components.tabs.Tab;
import net.minecraft.client.gui.components.tabs.TabManager;
import net.minecraft.client.gui.components.tabs.TabNavigationBar;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

// 跨版本配置界面共用的原版导航栏与选中状态
abstract class ConfigTabScreen extends Screen {
    private Navigation navigation;

    // 每次重建使用独立管理器，旧导航栏的延迟焦点事件不能切换新表单
    static final class Navigation extends TabManager {
        private final boolean locked;
        private final Tab[] tabs;
        private final TabNavigationBar bar;
        private IntConsumer select;

        // 初次选中只恢复视觉状态，随后才接入表单回调
        Navigation(int width, List<Component> titles, int selected, boolean locked, IntConsumer select) {
            super(widget -> {}, widget -> {});
            tabs = new Tab[titles.size()];
            bar = ConfigTabs.create(this, width, titles, tabs);
            bar.selectTab(selected, false);
            this.locked = locked;
            this.select = select;
        }

        // 原版点击命中后直接返回，重建表单不会继续遍历旧组件列表
        @Override
        public void setCurrentTab(Tab target, boolean sound) {
            if (locked || target == getCurrentTab()) return;
            super.setCurrentTab(target, sound);
            // 将原版选中的标签映射到表单页索引
            if (select != null) select.accept(List.of(tabs).indexOf(target));
        }

        // 仅暴露当前导航栏供界面挂载
        TabNavigationBar bar() {
            return bar;
        }

        // 停用旧控件的切页入口
        void detach() {
            select = null;
        }
    }

    // 保留原版界面的标题和焦点处理
    ConfigTabScreen(Component title) {
        super(title);
    }

    // 移除表单前先断开旧导航栏
    @Override
    protected void clearWidgets() {
        if (navigation != null) navigation.detach();
        super.clearWidgets();
    }

    // 保存期间锁定当前页，避免视觉选中态偏离表单
    final TabNavigationBar showTabs(List<Component> titles, int selected, boolean locked, IntConsumer select) {
        navigation = new Navigation(width, titles, selected, locked, select);
        return addRenderableWidget(navigation.bar());
    }
}
