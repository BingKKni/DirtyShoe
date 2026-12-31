package io.github.bingkkni.dirtyshoe.client.compat.extragore;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.context.StringRange;
import io.github.bingkkni.dirtyshoe.client.DirtyCommands;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import io.github.bingkkni.dirtyshoe.core.session.DirtyMessages;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;

// Extra Gore 动态血渍指令控制器：严格执行环境授权、精确发送拦截与私有补全树隔离
public final class BloodCommands {
    // 血渍子命令匹配类型常量
    public static final class Subcommand {
        public static final int NONE = 0; // 非血渍子命令
        public static final int COVERAGE = 1; // 血渍覆盖率子命令
        public static final int CONCENTRATION = 2; // 血渍浓度子命令

        private Subcommand() {}
    }

    // 指令名称与权限常量
    private static final class Const {
        private static final int OP_LEVEL = 2; // 纯净多人服要求的操作员权限等级
        private static final String ROOT_SHORT = "dirtyshoe"; // 短根指令名
        private static final String ROOT_FULL = "dirtyshoe:dirtyshoe"; // 带命名空间根指令名
        private static final String SET_LITERAL = "set"; // 设置分支字面量
        private static final String COVERAGE_LITERAL = "bloodcoverage"; // 血渍覆盖率字面量
        private static final String CONCENTRATION_LITERAL = "bloodconcentration"; // 血渍浓度字面量
        private static final List<String> BLOOD_SUBCOMMANDS = List.of(COVERAGE_LITERAL, CONCENTRATION_LITERAL); // 补全候选清单
        private static final Suggestions EMPTY_SUGGESTIONS = new Suggestions(StringRange.at(0), List.of()); // 复用的空补全结果

        private Const() {}
    }

    public static final DirtyCommands.Extension EXTENSION = new DirtyCommands.Extension() { // 供 DirtyCommands 挂载的发送拦截与帮助菜单扩展回调
        // 仅消费精确命中的血渍子命令，其余指令完全放行
        @Override
        public boolean intercept(String input) {
            return BloodCommands.intercept(input);
        }

        // 仅在当前环境具备血渍指令授权时追加帮助项
        @Override
        public boolean showBloodHelp() {
            return BloodCommands.isAuthorized(Minecraft.getInstance());
        }
    };

    private static volatile int policyGeneration;
    private static CommandDispatcher<SharedSuggestionProvider> dispatcher;

    private BloodCommands() {}

    // 返回当前授权策略修订代际，供异步补全丢弃撤权前的旧结果
    public static int policyGeneration() {
        return policyGeneration;
    }

    // 策略变更或会话重置时递增代际并立即丢弃私有补全解析树
    public static void onPolicyChanged() {
        policyGeneration++;
        dispatcher = null;
    }

    // 按当前环境判定是否授权执行及补全血渍子命令
    public static boolean isAuthorized(Minecraft mc) {
        DirtyShoeEngine engine;

        if (!ExtraGoreBridge.isAvailable() || mc == null || mc.player == null || mc.level == null) return false;
        engine = DirtyShoeClient.engine();
        if (engine == null || engine.session.protocolMismatch) return false;
        // 权威同步连接完全服从服务端下发策略，绝不回退本地 OP 检查
        if (engine.session.serverSynced) {
            return engine.session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS);
        }
        if (mc.getSingleplayerServer() != null) return false;
        return engine.session.isLocalLoaded() && mc.player.hasPermissions(Const.OP_LEVEL);
    }

    // 精确解析输入是否命中血渍覆盖率或浓度子命令，绝不误吞其他子命令
    public static int matchBloodSubcommand(String input) {
        String command;
        String[] parts;

        if (input == null) return Subcommand.NONE;
        command = stripLeadingSlash(input);
        if (command.isEmpty()) return Subcommand.NONE;
        parts = command.split("\\p{javaWhitespace}+", 4);
        if (parts.length < 3) return Subcommand.NONE;
        if (!Const.ROOT_SHORT.equalsIgnoreCase(parts[0]) && !Const.ROOT_FULL.equalsIgnoreCase(parts[0])) {
            return Subcommand.NONE;
        }
        if (!Const.SET_LITERAL.equalsIgnoreCase(parts[1])) return Subcommand.NONE;
        if (Const.COVERAGE_LITERAL.equalsIgnoreCase(parts[2])) return Subcommand.COVERAGE;
        if (Const.CONCENTRATION_LITERAL.equalsIgnoreCase(parts[2])) return Subcommand.CONCENTRATION;
        return Subcommand.NONE;
    }

    // 提取第三个词元之后的剩余参数文本并去除首尾空白
    public static String extractValueArg(String input) {
        String command;
        String[] parts;

        if (input == null) return "";
        command = stripLeadingSlash(input);
        parts = command.split("\\p{javaWhitespace}+", 4);
        return parts.length < 4 ? "" : parts[3].strip();
    }

    // 去除首尾空白以及可选的前导斜杠和后续空白
    private static String stripLeadingSlash(String input) {
        String command = input.strip();

        if (command.startsWith("/")) command = command.substring(1).stripLeading();
        return command;
    }

    // 拦截并本地消费血渍子命令；无权时伪装为原版未知指令以防暴露模组存在
    private static boolean intercept(String input) {
        int sub = matchBloodSubcommand(input);
        Minecraft mc;
        DirtyShoeEngine engine;
        OptionalDouble value;

        if (sub == Subcommand.NONE) return false;
        mc = Minecraft.getInstance();
        if (!isAuthorized(mc)) {
            if (mc != null && mc.player != null) {
                mc.player.displayClientMessage(
                    Component.translatable("command.unknown.command").withStyle(ChatFormatting.RED),
                    false
                );
            }
            return true;
        }
        value = CommandInput.parsePercent(extractValueArg(input));
        if (value.isEmpty()) {
            DirtyCommands.rawLine(DirtyMessages.invalidPercent(DirtyCommands.CLIENT_TR));
            return true;
        }
        engine = DirtyShoeClient.engine();
        if (sub == Subcommand.COVERAGE) {
            engine.blood.setLocalBloodCoverage(mc, value.getAsDouble());
            DirtyCommands.rawLine(DirtyMessages.setBloodCoverage(DirtyCommands.CLIENT_TR, value.getAsDouble()));
        } else if (!engine.blood.setLocalBloodConcentration(mc, value.getAsDouble())) {
            DirtyCommands.rawLine(DirtyMessages.noBlood(DirtyCommands.CLIENT_TR));
        } else {
            DirtyCommands.rawLine(DirtyMessages.setBloodConcentration(DirtyCommands.CLIENT_TR, value.getAsDouble()));
        }
        return true;
    }

    // 懒构建不含兜底节点的私有血渍解析树，仅在授权时创建
    private static CommandDispatcher<SharedSuggestionProvider> privateDispatcher() {
        CommandDispatcher<SharedSuggestionProvider> next;

        if (dispatcher != null) return dispatcher;
        next = new CommandDispatcher<>();
        next.register(LiteralArgumentBuilder.<SharedSuggestionProvider>literal(Const.ROOT_SHORT)
            .then(LiteralArgumentBuilder.<SharedSuggestionProvider>literal(Const.SET_LITERAL)
                .then(valueBranch(Const.COVERAGE_LITERAL))
                .then(valueBranch(Const.CONCENTRATION_LITERAL))));
        next.register(LiteralArgumentBuilder.<SharedSuggestionProvider>literal(Const.ROOT_FULL)
            .then(LiteralArgumentBuilder.<SharedSuggestionProvider>literal(Const.SET_LITERAL)
                .then(valueBranch(Const.COVERAGE_LITERAL))
                .then(valueBranch(Const.CONCENTRATION_LITERAL))));
        dispatcher = next;
        return next;
    }

    // 构造单个血渍百分比补全分支节点
    private static LiteralArgumentBuilder<SharedSuggestionProvider> valueBranch(String name) {
        return LiteralArgumentBuilder.<SharedSuggestionProvider>literal(name)
            .then(RequiredArgumentBuilder.<SharedSuggestionProvider, String>argument("value", StringArgumentType.greedyString())
                .suggests((ctx, builder) -> {
                    for (String option : CommandInput.Const.PERCENT_SUGGESTIONS) {
                        if (option.startsWith(builder.getRemaining())) builder.suggest(option);
                    }
                    return builder.buildFuture();
                }));
    }

    // 增强聊天框 TAB 补全：仅在授权时合并子命令或接管百分比参数补全
    public static void augmentSuggestions(
        Minecraft mc,
        String value,
        int cursor,
        boolean commandsOnly,
        boolean allowSuggestions,
        boolean keepSuggestions,
        CompletableFuture<Suggestions> existing,
        Consumer<ParseResults<SharedSuggestionProvider>> parseSink,
        Consumer<CompletableFuture<Suggestions>> futureSink
    ) {
        int cmdStart;
        int idx;
        int tok0Start;
        int tok0End;
        int tok1Start;
        int tok1End;
        int tok2Start;
        int tok2End;
        int gen;
        String before;
        String tok0;
        String tok1;
        String tok2;
        String prefix;
        List<String> matches;
        StringReader reader;
        ParseResults<SharedSuggestionProvider> parsed;
        CompletableFuture<Suggestions> merged;

        // 命令方块在服务端执行，严禁注入纯客户端血渍补全
        if (commandsOnly || !allowSuggestions || keepSuggestions || !isAuthorized(mc) || value == null || cursor < 0) return;
        before = value.substring(0, Math.min(cursor, value.length()));
        if (!before.startsWith("/")) return;
        cmdStart = 1;
        while (cmdStart < before.length() && Character.isWhitespace(before.charAt(cmdStart))) cmdStart++;
        tok0Start = cmdStart;
        idx = tok0Start;
        while (idx < before.length() && !Character.isWhitespace(before.charAt(idx))) idx++;
        tok0End = idx;
        tok0 = before.substring(tok0Start, tok0End);
        if (!Const.ROOT_SHORT.equalsIgnoreCase(tok0) && !Const.ROOT_FULL.equalsIgnoreCase(tok0)) return;

        while (idx < before.length() && Character.isWhitespace(before.charAt(idx))) idx++;
        tok1Start = idx;
        while (idx < before.length() && !Character.isWhitespace(before.charAt(idx))) idx++;
        tok1End = idx;
        if (tok1End == tok1Start || tok1End == before.length()) return;
        tok1 = before.substring(tok1Start, tok1End);
        if (!Const.SET_LITERAL.equalsIgnoreCase(tok1)) return;

        while (idx < before.length() && Character.isWhitespace(before.charAt(idx))) idx++;
        tok2Start = idx;
        while (idx < before.length() && !Character.isWhitespace(before.charAt(idx))) idx++;
        tok2End = idx;
        gen = policyGeneration;

        if (tok2End == before.length()) {
            // 光标停留在第三个词元内部或刚输入 set 后空格时合并血渍子命令候选项
            prefix = before.substring(tok2Start, tok2End).toLowerCase(Locale.ROOT);
            matches = new ArrayList<>(2);
            for (String candidate : Const.BLOOD_SUBCOMMANDS) {
                if (candidate.startsWith(prefix)) matches.add(candidate);
            }
            if (matches.isEmpty()) return;
            if (existing != null) {
                merged = existing.thenApply(orig -> mergeSuggestions(mc, orig, tok2Start, cursor, matches, gen));
            } else {
                merged = CompletableFuture.completedFuture(mergeSuggestions(mc, Const.EMPTY_SUGGESTIONS, tok2Start, cursor, matches, gen));
            }
            futureSink.accept(merged);
            return;
        }

        tok2 = before.substring(tok2Start, tok2End);
        if (!Const.COVERAGE_LITERAL.equalsIgnoreCase(tok2) && !Const.CONCENTRATION_LITERAL.equalsIgnoreCase(tok2)) return;
        if (mc.player == null || mc.player.connection == null) return;
        // 保持原始输入框偏移坐标解析百分比参数
        reader = new StringReader(value);
        reader.setCursor(cmdStart);
        parsed = privateDispatcher().parse(reader, mc.player.connection.getSuggestionsProvider());
        parseSink.accept(parsed);
        merged = privateDispatcher().getCompletionSuggestions(parsed, cursor)
            .thenApply(result -> (policyGeneration == gen && isAuthorized(mc)) ? result : Const.EMPTY_SUGGESTIONS);
        futureSink.accept(merged);
    }

    // 异步合并原补全结果与血渍候选，并在完成时复验策略代际防撤权回显
    private static Suggestions mergeSuggestions(
        Minecraft mc,
        Suggestions original,
        int start,
        int end,
        List<String> matches,
        int expectedGen
    ) {
        int rangeStart = start;
        int rangeEnd = end;
        Map<String, Suggestion> merged;
        List<Suggestion> sorted;

        if (policyGeneration != expectedGen || !isAuthorized(mc)) return original;
        merged = new LinkedHashMap<>();
        if (original != null) {
            if (!original.isEmpty()) {
                rangeStart = Math.min(rangeStart, original.getRange().getStart());
                rangeEnd = Math.max(rangeEnd, original.getRange().getEnd());
            }
            for (Suggestion item : original.getList()) merged.putIfAbsent(item.getText(), item);
        }
        for (String match : matches) {
            merged.putIfAbsent(match, new Suggestion(StringRange.between(start, end), match));
        }
        sorted = new ArrayList<>(merged.values());
        sorted.sort(Comparator.comparing(Suggestion::getText));
        return new Suggestions(StringRange.between(rangeStart, rangeEnd), sorted);
    }
}
