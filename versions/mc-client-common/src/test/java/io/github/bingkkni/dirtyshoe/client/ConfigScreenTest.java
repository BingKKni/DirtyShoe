package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.client.DirtyShoeConfigScreen.Layout;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeConfigScreen.PagePositions;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeConfigScreen.Pager;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeConfigScreen.SaveResult;
import io.github.bingkkni.dirtyshoe.core.storage.ConfigEditorModel;
import io.github.bingkkni.dirtyshoe.core.storage.ConfigEditorModel.BlockRow;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.AbstractContainerEventHandler;
import net.minecraft.client.gui.components.tabs.Tab;
import net.minecraft.client.gui.components.tabs.TabManager;
import net.minecraft.client.gui.components.tabs.TabNavigationBar;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 各代界面必须能够链接且不依赖可选菜单的运行时类
class ConfigScreenTest {
    // 读取本目标编译后的实际入口
    private String resource(String path) throws IOException {
        try (var stream = getClass().getResourceAsStream(path)) {
            assertNotNull(stream, path);
            return new String(stream.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    // 检查工厂注册和父界面构造签名
    @Test
    void factory() throws ReflectiveOperationException, IOException {
        String entry;

        assertNotNull(DirtyShoeConfigScreen.class.getConstructor(Screen.class));
        if (getClass().getResource("ModMenuIntegration.class") != null) {
            entry = resource("ModMenuIntegration.class");
            assertTrue(resource("/fabric.mod.json").contains("dirtyshoe.client.ModMenuIntegration"));
            assertTrue(entry.contains("getModConfigScreenFactory"));
            assertFalse(getClass().getClassLoader().getResources("com/terraformersmc/modmenu/api/ModMenuApi.class").hasMoreElements());
        } else {
            entry = getClass().getResource("ClientBootstrap.class") != null
                ? resource("ClientBootstrap.class") : resource("/io/github/bingkkni/dirtyshoe/DirtyShoeClient.class");
            assertTrue(entry.contains("registerExtensionPoint"));
            assertTrue(entry.contains("ConfigScreenFactory"));
        }
        assertTrue(entry.contains("DirtyShoeConfigScreen"));
    }

    // 翻页重建控件后，原版容器应清除旧按钮焦点并允许新按钮获焦
    @Test
    void pageButtonFocus() {
        List<Button> buttons = new ArrayList<>();
        AbstractContainerEventHandler container = new AbstractContainerEventHandler() {
            // 提供当前页的真实按钮列表
            @Override
            public List<Button> children() {
                return buttons;
            }
        };
        Button previous = Button.builder(Component.empty(), button -> {}).build();
        Button current = Button.builder(Component.empty(), button -> {}).build();

        buttons.add(previous);
        container.setFocused(DirtyShoeConfigScreen.activeFocus(container.children(), previous));
        assertSame(previous, container.getFocused());
        assertTrue(previous.isFocused());
        buttons.set(0, current);
        // 点击回调结束后仍可能收到旧按钮的焦点请求
        container.setFocused(DirtyShoeConfigScreen.activeFocus(container.children(), previous));
        assertNull(container.getFocused());
        assertFalse(previous.isFocused());
        container.setFocused(DirtyShoeConfigScreen.activeFocus(container.children(), current));
        assertSame(current, container.getFocused());
        assertTrue(current.isFocused());
    }

    // 模拟点击后才分派焦点，回车和空格均不得再次触发已移除的上一页按钮
    @Test
    void stalePageFocus() {
        Pager pager = new Pager();
        Runnable next = () -> pager.flip(1);
        Runnable previous = () -> pager.flip(-1);
        Runnable focused;

        pager.resize(3, 2);
        next.run();
        assertEquals(1, pager.page);
        assertFalse(pager.flip(1));
        previous.run();
        assertEquals(0, pager.page);
        focused = DirtyShoeConfigScreen.activeFocus(List.of(next), previous);
        assertNull(focused);
        for (String key : List.of("Enter", "Space")) {
            if (focused != null) focused.run();
            // 即使绕过焦点过滤重复调用旧回调，页码仍须合法
            previous.run();
            assertEquals(0, pager.page, key);
        }
        pager.page = -1;
        pager.resize(3, 2);
        assertEquals(0, pager.page);
        next.run();
        pager.resize(0, 2);
        assertEquals(0, pager.page);
    }

    // 过小窗口只留尺寸提示，正常窗口的最末行不能侵入操作栏
    @Test
    void smallWindows() {
        int top;
        int spacing;
        Layout layout;

        // 窗口宽度需计入表单左右外边距
        assertTrue(Layout.fit(DirtyShoeConfigScreen.Const.SIZE_HINT_WIDTH + 9, 200, false).compactHint());
        // 补入两侧留白后应能显示完整提示
        assertFalse(Layout.fit(DirtyShoeConfigScreen.Const.SIZE_HINT_WIDTH + 10, 200, false).compactHint());
        for (boolean authority : List.of(false, true)) {
            for (int height = 80; height <= 360; height++) {
                assertFalse(Layout.fit(249, height, authority).fits());
                layout = Layout.fit(250, height, authority);
                assertEquals(height >= (authority ? 171 : 157), layout.fits());
                if (!layout.fits()) continue;
                for (int headers = 0; headers <= 3; headers++) {
                    // 检查最拥挤页和额外留白页的最终控件边界
                    top = DirtyShoeConfigScreen.Const.TOP + headers * layout.step();
                    spacing = headers == 0 ? DirtyShoeConfigScreen.Const.GAP : 0;
                    // 按完整行数推算末行下沿，排除末尾行距
                    assertTrue(top + layout.capacity(top, spacing) * (layout.step() + spacing) - spacing <= layout.end());
                }
            }
        }
    }

    // 同一帧连续选页时同步替换表单，旧栏与保存期间的点击均无效
    @Test
    void immediateTabSwitch() {
        List<Component> titles = List.of(Component.literal("A"), Component.literal("B"));
        List<Integer> changes = new ArrayList<>();
        ConfigTabScreen.Navigation first = new ConfigTabScreen.Navigation(420, titles, 0, false, changes::add);
        ConfigTabScreen.Navigation second;
        ConfigTabScreen.Navigation locked;
        Tab selected;

        assertTrue(changes.isEmpty());
        first.bar().selectTab(1, false);
        assertEquals(List.of(1), changes);
        first.detach();
        second = new ConfigTabScreen.Navigation(420, titles, 1, false, changes::add);
        first.bar().selectTab(0, false);
        assertEquals(List.of(1), changes);
        second.bar().selectTab(0, false);
        assertEquals(List.of(1, 0), changes);
        locked = new ConfigTabScreen.Navigation(420, titles, 1, true, changes::add);
        selected = locked.getCurrentTab();
        locked.bar().selectTab(0, false);
        assertSame(selected, locked.getCurrentTab());
        assertEquals(List.of(1, 0), changes);
    }

    // 对比原版按钮滚动文字与页码控件在奇偶行高下的字形起点
    @Test
    void pageBaseline() {
        int height;
        int footer;
        int buttonY;

        for (int window = 157; window <= 400; window++) {
            // 按布局还原按钮和文字控件的实际边界
            footer = Layout.fit(400, window, false).footer();
            // 从行高扣除按钮留白得到控件高度
            height = Layout.fit(400, window, false).step() - 2;
            // 按原版按钮上下边界和字形高度计算文字基线
            buttonY = (footer + footer + height - 9) / 2 + 1;
            // 对比页码居中后的字形位置与按钮基线
            assertEquals(buttonY, PagePositions.textY(footer) + (height - 9) / 2);
        }
    }

    // 搜索提交后鼠标已转移时，刷新只能恢复实际获焦的字段
    @Test
    void searchFocus() {
        Object search = new Object();
        Object rule = new Object();
        Map<String, Object> controls = Map.of("search", search, "rule", rule);

        assertTrue(DirtyShoeConfigScreen.needsRefresh(false, true, false, false));
        assertEquals("search", DirtyShoeConfigScreen.focusedKey(controls, search));
        assertEquals("rule", DirtyShoeConfigScreen.focusedKey(controls, rule));
        assertNull(DirtyShoeConfigScreen.focusedKey(controls, null));
    }

    // 握手完成和断线均触发提示刷新，写盘时保持控件冻结
    @Test
    void authorityRefresh() {
        for (boolean displayed : List.of(true, false)) {
            assertTrue(DirtyShoeConfigScreen.needsRefresh(false, false, displayed, !displayed));
            assertFalse(DirtyShoeConfigScreen.needsRefresh(false, false, displayed, displayed));
            assertFalse(DirtyShoeConfigScreen.needsRefresh(true, true, displayed, !displayed));
        }
    }

    // 实例化目标版本的原版控件，逐项检查标签与管理器的一致性
    @Test
    void nativeTabSelection() {
        List<Component> titles = DirtyShoeConfigScreen.Const.TABS.stream().<Component>map(Component::literal).toList();
        Tab[] tabs = new Tab[titles.size()];
        TabManager manager = new TabManager(widget -> {}, widget -> {});
        TabNavigationBar bar = ConfigTabs.create(manager, 420, titles, tabs);

        assertEquals(titles.size(), bar.children().size());
        for (int i = 0; i < titles.size(); i++) {
            bar.selectTab(i, false);
            assertSame(tabs[i], manager.getCurrentTab());
        }
    }

    // 检查每个目标实际链接的原版标签栏和页码位置
    @Test
    void tabsAndCenteredPager() throws IOException {
        int step = 22;
        PagePositions positions;
        Pager pager = new Pager();

        assertEquals(List.of("general", "multiplayer", "rain", "dimensions", "biomes", "blocks", "actions"),
            DirtyShoeConfigScreen.Const.TABS);
        assertTrue(resource("ConfigTabs.class").contains("TabNavigationBar"));
        assertFalse(resource("DirtyShoeConfigScreen.class").contains("status"));
        assertEquals(14, new ConfigEditorModel(new DirtyShoeConfig()).actions().size());
        pager.resize(new ConfigEditorModel(new DirtyShoeConfig()).actions().size(), Layout.fit(400, 240, false).capacity(DirtyShoeConfigScreen.Const.TOP, 0));
        assertEquals(3, pager.pages);
        assertTrue(pager.flip(1));
        for (int width : List.of(320, 427, 854)) {
            for (int pixels : List.of(15, 22, 75)) {
                // 按实际字宽计算翻页栏坐标
                positions = PagePositions.center(width, step, pixels);
                // 两侧按钮内缘的中点与页码中心相差至多半个像素
                assertEquals((width - pixels) / 2, positions.text());
                // 检查两侧按钮内缘相对窗口中心对称
                assertTrue(Math.abs(positions.previous() + step - 2 + positions.next() - width) <= 1);
                // 比较页码中心和按钮间隙中心，允许像素取整误差
                assertTrue(Math.abs(positions.text() * 2 + pixels - positions.previous() - step + 2 - positions.next()) <= 1);
            }
        }
    }

    // 从真实客户端配置载入混写规则，重置单方块后标签仍可独立保存和删除
    @Test
    void mixedBlockRules(@TempDir Path dir) throws IOException {
        String id = "mod:stone";
        GroundRules rules;
        ConfigEditorModel model;

        Files.writeString(dir.resolve(DirtyShoeConfig.Const.FILE_NAME),
            "{\"blocks\":{\"#mod:stone\":9,\"mod:stone\":3},\"blockTags\":{\"#mod:stone\":2}}");
        rules = new GroundRules(dir, LoggerFactory.getLogger("DirtyShoe"));
        model = rules.editor();
        assertTrue(model.valid());
        model.removeRule(new BlockRow(id, 3, true, false));
        assertTrue(rules.save(model, Runnable::run).join());
        assertTrue(rules.config.blocks.isEmpty());
        assertEquals(2, rules.config.blockTags.get("#" + id));
        model.removeRule(new BlockRow("#" + id, 2, true, true));
        assertTrue(rules.save(model, Runnable::run).join());
        assertTrue(rules.config.blockTags.isEmpty());
    }

    // 数值框的空值提示仅包含范围
    @Test
    void shortHints() {
        assertEquals("0~10", DirtyShoeConfigScreen.rangeHint(10));
        assertEquals("0~1", DirtyShoeConfigScreen.rangeHint(1));
        assertEquals("0~2.5", DirtyShoeConfigScreen.rangeHint(2.5));
    }

    // 客户端必须等服务端确认，区分写盘失败、正常重载和异常完成
    @Test
    void waitForReload() {
        CompletableFuture<Boolean> saved = CompletableFuture.completedFuture(true);
        CompletableFuture<Boolean> server = new CompletableFuture<>();
        CompletableFuture<Integer> result = DirtyShoeConfigScreen.saveResult(saved, () -> server, Runnable::run);

        assertFalse(result.isDone());
        server.complete(false);
        assertEquals(SaveResult.RELOAD_FAILED, result.join());
        assertEquals(SaveResult.OK, DirtyShoeConfigScreen.saveResult(saved, () -> saved, Runnable::run).join());
        assertEquals(SaveResult.RELOAD_FAILED, DirtyShoeConfigScreen.saveResult(saved,
            () -> CompletableFuture.failedFuture(new IOException()), Runnable::run).join());
        assertEquals(SaveResult.WRITE_FAILED, DirtyShoeConfigScreen.saveResult(CompletableFuture.completedFuture(false),
            () -> { throw new AssertionError(); }, Runnable::run).join());
    }

    // 使用本版本的运行规则验证界面绑定与保存边界
    @Test
    void binding(@TempDir Path dir) throws IOException {
        GroundRules rules = new GroundRules(dir, LoggerFactory.getLogger("DirtyShoe"));
        ConfigEditorModel model = rules.editor();
        String screen = resource("DirtyShoeConfigScreen.class");

        assertTrue(screen.contains("ConfigEditorModel"));
        assertTrue(resource("GroundRules.class").contains("invalidateCache"));
        assertTrue(screen.contains("reloadRules"));
        assertTrue(screen.contains("applyLocalArmorCheck"));
        assertTrue(resource("ClientSession.class").contains("applyLocalArmorCheck"));
        assertTrue(resource("DirtyShoeEngine.class").contains("applyLocalArmorCheck"));
        model.draft().showHudEffects = false;
        assertTrue(rules.showHudEffects());
        assertTrue(rules.save(model, Runnable::run).join());
        assertFalse(rules.showHudEffects());
    }
}
