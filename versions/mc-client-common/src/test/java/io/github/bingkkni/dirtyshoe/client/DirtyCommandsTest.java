package io.github.bingkkni.dirtyshoe.client;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 在真实本地指令树上区分接管、报错和派发
class DirtyCommandsTest {
    // 递归确认权威模式下所有本地节点独立拒绝访问
    private static void assertVisibility(CommandNode<Object> node, boolean visible) {
        assertEquals(visible, node.canUse(new Object()), node.getName());
        for (CommandNode<Object> child : node.getChildren()) assertVisibility(child, visible);
    }

    // 动态条件必须覆盖每个字面量、参数和错误兜底节点
    @Test
    void authorityDisablesEveryDescendant() {
        AtomicBoolean local = new AtomicBoolean(false);
        CommandNode<Object> root = DirtyCommands.<Object>tree(local::get, (action, value, level, flag) -> {}, message -> {}).build();

        assertVisibility(root, false);
        local.set(true);
        assertVisibility(root, true);
        local.set(false);
        assertVisibility(root, false);
    }

    // 单边语法错误只提示一次，其他根命令与权威连接不触发派发
    @Test
    void interceptOnlyLocalRoot() {
        AtomicInteger errors = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        CommandDispatcher<Object> dispatcher = new CommandDispatcher<>();
        List<String> invalid = List.of("/dirtyshoe xxx", " /DiRtYsHoE wrong ", "dirtyshoe set effect wet 30 256",
            "dirtyshoe set effect dry 0 yes", "dirtyshoe set effect wet -1 0", "dirtyshoe set coverage 101%",
            "dirtyshoe set effect wet clear 1", "dirtyshoe set effect wet 60 2 invalid", "dirtyshoe reload");

        dispatcher.register(DirtyCommands.tree(() -> true, (action, value, level, flag) -> calls.incrementAndGet(),
            message -> errors.incrementAndGet()));
        for (String input : invalid) assertTrue(DirtyCommands.intercept(input, true, dispatcher, errors::incrementAndGet));
        assertFalse(DirtyCommands.intercept("/dirtyshoe2 xxx", true, dispatcher, errors::incrementAndGet));
        assertFalse(DirtyCommands.intercept("say dirtyshoe", true, dispatcher, errors::incrementAndGet));
        assertFalse(DirtyCommands.intercept("/dirtyshoe xxx", false, dispatcher, errors::incrementAndGet));
        assertFalse(DirtyCommands.intercept("/dirtyshoe current", false, dispatcher, errors::incrementAndGet));
        assertEquals(0, calls.get());
        assertTrue(DirtyCommands.intercept(" /dirtyshoe current ", true, dispatcher, errors::incrementAndGet));
        assertEquals(1, calls.get());
        assertEquals(invalid.size(), errors.get());
    }

    // 加载器绕过发送拦截直接执行时也必须收到唯一且对应的翻译键
    @Test
    void directDispatchReportsInvalidInput() throws Exception {
        CommandDispatcher<Object> dispatcher = new CommandDispatcher<>();
        List<String> errors = new ArrayList<>();

        dispatcher.register(DirtyCommands.tree(() -> true, (action, value, level, flag) -> { throw new AssertionError(); },
            message -> errors.add(message.apply((key, args) -> key))));
        for (String tail : List.of("coverage 101%", "concentration NaN", "effect wet -1", "effect dry bad 1",
                "effect wet 1 256", "effect dry 1 2 bad", "armorcheck", "armorcheck enable extra")) {
            assertEquals(0, dispatcher.execute("dirtyshoe set " + tail, new Object()));
        }
        assertEquals(List.of("dirtyshoe.command.invalid_percent", "dirtyshoe.command.invalid_percent",
            "dirtyshoe.command.invalid_duration", "dirtyshoe.command.invalid_duration",
            "dirtyshoe.command.invalid_level", "dirtyshoe.command.invalid_syntax",
            "dirtyshoe.command.invalid_syntax", "dirtyshoe.command.invalid_syntax"), errors);
    }

    // 检查完整动作参数，确保所有清除写法等价
    @Test
    void dispatchEffectsAndArmor() {
        CommandDispatcher<Object> dispatcher = new CommandDispatcher<>();
        List<Invocation> calls = new ArrayList<>();
        Runnable invalid = () -> { throw new AssertionError(); };
        String prefix;
        Invocation clear;

        dispatcher.register(DirtyCommands.tree(() -> true,
            (action, value, level, flag) -> calls.add(new Invocation(action, value, level, flag)), message -> invalid.run()));
        assertTrue(DirtyCommands.intercept("/dirtyshoe set armorcheck enable", true, dispatcher, invalid));
        assertEquals(List.of(new Invocation(DirtyCommands.Action.ARMOR_CHECK, 0, 0, true)), calls);
        for (int action : List.of(DirtyCommands.Action.EFFECT_WET, DirtyCommands.Action.EFFECT_DRY)) {
            calls.clear();
            prefix = "dirtyshoe set effect " + (action == DirtyCommands.Action.EFFECT_WET ? "wet " : "dry ");
            clear = new Invocation(action, 0, 0, false);
            for (String tail : List.of("clear", "0", "0 1", "infinity 0", "60 255 true", "60")) {
                assertTrue(DirtyCommands.intercept(prefix + tail, true, dispatcher, invalid));
            }
            assertEquals(List.of(clear, clear, clear, clear, new Invocation(action, 60, 255, true),
                new Invocation(action, 60, 1, false)), calls);
        }
    }

    // 解析和请求补全时不应执行命令
    @Test
    void completionDoesNotExecute() {
        CommandDispatcher<Object> dispatcher = new CommandDispatcher<>();
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();

        dispatcher.register(DirtyCommands.tree(() -> true, (action, value, level, flag) -> calls.incrementAndGet(),
            message -> errors.incrementAndGet()));
        for (String suffix : List.of("inf", "60 25", "60 1 t")) {
            assertFalse(dispatcher.getCompletionSuggestions(dispatcher.parse("dirtyshoe set effect wet " + suffix,
                new Object())).join().isEmpty());
        }
        assertEquals(0, calls.get());
        assertEquals(0, errors.get());
    }

    // 捕获一次实际派发的全部参数
    private record Invocation(int action, double value, int level, boolean flag) {}
}
