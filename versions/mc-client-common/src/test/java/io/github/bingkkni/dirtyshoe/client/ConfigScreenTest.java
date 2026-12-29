package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.client.DirtyShoeConfigScreen.Layout;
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
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.AbstractContainerEventHandler;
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
        Layout layout;

        for (int[] size : List.of(new int[]{120, 240}, new int[]{214, 90}, new int[]{96, 80}, new int[]{28, 240})) {
            layout = Layout.fit(size[0], size[1]);
            assertFalse(layout.fits());
            assertTrue(layout.span() > 2 && layout.span() <= size[0]);
            assertTrue(layout.step() > 2 && layout.step() <= size[1]);
        }
        for (int height = 134; height <= 360; height++) {
            layout = Layout.fit(250, height);
            assertTrue(layout.fits());
            assertTrue(layout.span() - layout.step() * 5 > 2);
            assertTrue(layout.span() / 5 > 4 && layout.step() > 4);
            for (int headers = 1; headers <= 5; headers++) {
                // 计算各分区表头之后的首行位置
                top = 3 + headers * layout.step();
                assertTrue(layout.capacity(top) >= 1);
                assertTrue(top + layout.capacity(top) * layout.step() <= layout.footer());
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
