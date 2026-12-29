package io.github.bingkkni.dirtyshoe.server;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import io.github.bingkkni.dirtyshoe.core.session.DirtyMessages;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.Collections;
import java.util.OptionalDouble;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands.CommandSelection;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

// 全环境（集成服与专用服）原生 Brigadier 指令树，玩家指令直接交由权威核心处理
public final class DirtyShoeServerCommands {
    // 客户端命令包解码后仅登记精确目标节点的参数实例
    private static final class Const {
        private static final Set<Object> CLIENT_TARGETS = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>())); // 不持有旧连接命令树

        private Const() {}
    }

    private DirtyShoeServerCommands() {}

    // 只由客户端命令包混入调用，服务器原始参数不参与解码登记
    public static void registerDecodedTargets(CommandNode<?> root) {
        CommandNode<?> command;
        CommandNode<?> set;
        CommandNode<?> branch;

        for (String name : List.of("dirtyshoe", "dirtyshoe:dirtyshoe")) {
            command = root.getChild(name);
            set = command == null ? null : command.getChild("set");
            if (set == null) continue;
            for (String kind : List.of("armorcheck", "coverage", "concentration", "effect")) {
                branch = set.getChild(kind);
                if (branch != null && branch.getChild("targets") instanceof ArgumentCommandNode<?, ?> target) {
                    Const.CLIENT_TARGETS.add(CommandPlatform.unwrapTargetsArgument(target.getType()));
                }
            }
        }
    }

    // 供原版参数混入核对选择器放行范围
    public static boolean ownsTargetsArgument(Object argument) {
        return CommandPlatform.ownsTargetsArgument(argument);
    }

    // 客户端解码后原版参数实例会变化，按完整根命令与参数位置限定选择器入口
    public static boolean allowsTargetSelectors(Object argument, StringReader reader) {
        String prefix;
        String[] words;

        if (ownsTargetsArgument(argument)) return true;
        if (!Const.CLIENT_TARGETS.contains(argument)) return false;
        prefix = reader.getString().substring(0, reader.getCursor()).stripLeading();
        if (prefix.startsWith("/")) prefix = prefix.substring(1);
        words = prefix.strip().split("\\s+");
        return words.length == 3 && (words[0].equals("dirtyshoe") || words[0].equals("dirtyshoe:dirtyshoe"))
            && words[1].equals("set") && List.of("armorcheck", "coverage", "concentration", "effect").contains(words[2]);
    }

    // 根据具体设置分支的他人权限生成候选，基础权限只公开自己
    public static List<String> targetSuggestions(MinecraftServer server, ServerPlayer player, DirtyPermission permission) {
        DirtyShoeServer adapter = server == null ? null : DirtyShoeServer.get(server);
        List<String> choices = new ArrayList<>();

        if (adapter == null) return choices;
        if (player != null && !adapter.canUseCommand(player, permission)) {
            return List.of("@s", player.getName().getString());
        }
        choices.addAll(List.of("@s", "@a", "@p", "@r"));
        for (ServerPlayer online : server.getPlayerList().getPlayers()) choices.add(online.getName().getString());
        return choices;
    }

    // 注册完整指令树，根命令仅向至少拥有一个可用入口的来源开放
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, CommandSelection selection) {
        LiteralArgumentBuilder<CommandSourceStack> root = CommandPlatform.guarded("dirtyshoe", DirtyShoeServerCommands::canUseAny)
            .executes(ctx -> help(ctx.getSource()));
        LiteralArgumentBuilder<CommandSourceStack> armor = CommandPlatform.guarded("armorcheck",
            source -> canSet(source, DirtyPermission.ARMOR_CHECK, DirtyPermission.ARMOR_CHECK_OTHERS));
        LiteralArgumentBuilder<CommandSourceStack> effect = CommandPlatform.guarded("effect",
            source -> canSet(source, DirtyPermission.EFFECT, DirtyPermission.EFFECT_OTHERS));
        LiteralArgumentBuilder<CommandSourceStack> armorLiteral;
        LiteralArgumentBuilder<CommandSourceStack> effectLiteral;
        RequiredArgumentBuilder<CommandSourceStack, ?> armorTargets = CommandPlatform.players("targets", DirtyPermission.ARMOR_CHECK_OTHERS);
        RequiredArgumentBuilder<CommandSourceStack, ?> effectTargets = CommandPlatform.players("targets", DirtyPermission.EFFECT_OTHERS);

        for (String state : List.of("enable", "disable", "default")) {
            armorTargets.then(CommandPlatform.literal(state).executes(ctx -> armorCheck(ctx, true, state)));
            armorLiteral = CommandPlatform.guarded(state,
                source -> canSet(source, DirtyPermission.ARMOR_CHECK, DirtyPermission.ARMOR_CHECK_OTHERS))
                .executes(ctx -> armorCheck(ctx, false, state));

            for (String value : List.of("enable", "disable", "default")) {
                armorLiteral.then(CommandPlatform.literal(value).executes(ctx -> armorCheck(ctx, true, value)));
            }
            armor.then(armorLiteral);
        }
        for (String type : List.of("wet", "dry")) {
            effectTargets.then(buildEffectBranch(type, type.equals("wet"), true));
            effectLiteral = buildEffectBranch(type, type.equals("wet"), false);

            for (String value : List.of("wet", "dry")) effectLiteral.then(buildEffectBranch(value, value.equals("wet"), true));
            effect.then(effectLiteral);
        }
        armor.then(armorTargets);
        effect.then(effectTargets);
        root.then(playerCommand(DirtyPermission.HELP).executes(ctx -> help(ctx.getSource())));
        root.then(playerCommand(DirtyPermission.CURRENT).executes(ctx -> current(ctx.getSource())));
        root.then(CommandPlatform.guarded("set", DirtyShoeServerCommands::canUseSet)
            .then(armor).then(buildSetBranch("coverage", true)).then(buildSetBranch("concentration", false)).then(effect));
        root.then(CommandPlatform.guarded("reload", source -> isConsole(source) || canUse(source, DirtyPermission.RELOAD))
            .executes(ctx -> reload(ctx.getSource())));
        root.then(CommandPlatform.guarded("status", DirtyShoeServerCommands::isConsole).executes(ctx -> status(ctx.getSource())));
        dispatcher.register(root);
    }

    // 玩家基础节点与他人节点均可打开对应设置入口
    private static boolean canSet(CommandSourceStack source, DirtyPermission base, DirtyPermission others) {
        DirtyShoeServer adapter;

        if (source == null || source.getServer() == null) return false;
        if (source.getPlayer() != null) return canUse(source, base) || canUse(source, others);
        if (isConsole(source)) return true;
        adapter = DirtyShoeServer.get(source.getServer());
        return adapter != null && adapter.canManageSource(source);
    }

    // 非玩家来源只通过原版管理员授权进入设置树
    static boolean canUseSet(CommandSourceStack source) {
        return canSet(source, DirtyPermission.ARMOR_CHECK, DirtyPermission.ARMOR_CHECK_OTHERS)
            || canSet(source, DirtyPermission.SET, DirtyPermission.SET_OTHERS)
            || canSet(source, DirtyPermission.EFFECT, DirtyPermission.EFFECT_OTHERS);
    }

    // 具备任意权限的玩家与管理来源才可看到根命令
    static boolean canUseAny(CommandSourceStack source) {
        if (isConsole(source) || canUseSet(source)) return true;
        for (DirtyPermission permission : DirtyPermission.values()) {
            if (canUse(source, permission)) return true;
        }
        return false;
    }

    // 玩家只读入口依照独立权限展示
    private static LiteralArgumentBuilder<CommandSourceStack> playerCommand(DirtyPermission permission) {
        return CommandPlatform.guarded(permission.id, source -> canUse(source, permission));
    }

    // 目标分支必须先于吞掉剩余输入的自身百分比分支注册
    private static LiteralArgumentBuilder<CommandSourceStack> buildSetBranch(String name, boolean coverage) {
        return CommandPlatform.guarded(name, source -> canSet(source, DirtyPermission.SET, DirtyPermission.SET_OTHERS))
            .then(CommandPlatform.players("targets", DirtyPermission.SET_OTHERS)
                .executes(ctx -> executeSet(ctx, coverage, false))
                .then(CommandPlatform.greedyString("value", CommandInput.Const.PERCENT_SUGGESTIONS)
                    .executes(ctx -> executeSet(ctx, coverage, true))))
            .then(CommandPlatform.restrict(CommandPlatform.greedyString("value", CommandInput.Const.PERCENT_SUGGESTIONS),
                    source -> source != null && source.getPlayer() != null)
                .executes(ctx -> executeSet(ctx, coverage, false)));
    }

    // 清除与持续效果共用参数布局，执行时再区分自身与同名字面量目标
    private static LiteralArgumentBuilder<CommandSourceStack> buildEffectBranch(String name, boolean wet, boolean targeted) {
        return CommandPlatform.guarded(name, source -> source != null)
            .then(CommandPlatform.literal("clear").executes(ctx -> applyEffect(ctx, new CommandInput.Effect(wet, 0, 0, false), targeted)))
            .then(CommandPlatform.word("seconds", CommandInput.Const.DURATION_SUGGESTIONS)
                .executes(ctx -> executeEffect(ctx, wet, CommandInput.Const.DEFAULT_LEVEL, false, targeted))
                .then(CommandPlatform.integer("level", CommandInput.Const.MIN_LEVEL, CommandInput.Const.MAX_LEVEL, CommandInput.Const.LEVEL_SUGGESTIONS)
                    .executes(ctx -> executeEffect(ctx, wet, ctx.getArgument("level", Integer.class), false, targeted))
                    .then(CommandPlatform.hideParticles().executes(ctx -> executeEffect(ctx, wet,
                        ctx.getArgument("level", Integer.class), ctx.getArgument("hideParticles", Boolean.class), targeted)))));
    }

    // 判断原始来源是否为服务器控制台，排除玩家与命令方块
    static boolean isConsole(CommandSourceStack source) {
        MinecraftServer server;

        if (source == null || source.getEntity() != null) return false;
        server = source.getServer();
        return server != null && source.withSource(server) == source;
    }

    // 校验玩家来源与对应权限节点
    private static boolean canUse(CommandSourceStack source, DirtyPermission permission) {
        ServerPlayer player;
        DirtyShoeServer adapter;

        if (source == null) return false;
        player = source.getPlayer();
        if (player == null || source.getServer() == null) return false;
        adapter = DirtyShoeServer.get(source.getServer());
        // 首次下发命令树时玩家可能尚未加入在线玩家索引，直接检查指令源持有的实例
        return adapter != null && adapter.canUseCommand(player, permission);
    }

    // 解析并获取当前执行源对应的玩家与服务端适配器，失败时返回 null 并提示原因
    private static DirtyShoeServer requireAdapter(CommandSourceStack source) {
        ServerPlayer player;
        DirtyShoeServer adapter;

        if (source == null) return null;
        player = source.getPlayer();
        if (player == null) {
            source.sendFailure(legacy(DirtyMessages.playerOnly(DirtyMessages.translator("en_us"))));
            return null;
        }
        adapter = source.getServer() == null ? null : DirtyShoeServer.get(source.getServer());
        if (adapter == null) {
            source.sendFailure(legacy(DirtyMessages.notInWorld(DirtyMessages.translator("en_us"))));
            return null;
        }
        return adapter;
    }

    // 执行帮助菜单指令
    private static int help(CommandSourceStack source) {
        DirtyShoeServer adapter = requireAdapter(source);

        if (adapter == null) return 0;
        return adapter.core.commandHelp(source.getPlayer().getUUID()) ? Command.SINGLE_SUCCESS : 0;
    }

    // 执行当前状态查询指令
    private static int current(CommandSourceStack source) {
        DirtyShoeServer adapter = requireAdapter(source);

        if (adapter == null) return 0;
        return adapter.core.commandCurrent(source.getPlayer().getUUID()) ? Command.SINGLE_SUCCESS : 0;
    }

    // 从可选目标参数取得保序的玩家标识，自身布局只用于玩家
    private static Collection<UUID> targets(CommandContext<CommandSourceStack> ctx, boolean targeted) throws CommandSyntaxException {
        ServerPlayer named;

        if (!targeted) return List.of(ctx.getSource().getPlayerOrException().getUUID());
        if (ctx.getNodes().stream().anyMatch(node -> node.getNode().getName().equals("targets"))) {
            return CommandPlatform.getPlayers(ctx, "targets").stream().map(ServerPlayer::getUUID).toList();
        }
        named = ctx.getSource().getServer().getPlayerList().getPlayerByName(ctx.getNodes().get(3).getRange().get(ctx.getInput()));
        if (named == null) throw EntityArgument.NO_PLAYERS_FOUND.create();
        return List.of(named.getUUID());
    }

    // 非玩家执行者使用空标识，反馈始终发送回实际指令源
    private static UUID executor(CommandSourceStack source) {
        return source.getPlayer() == null ? null : source.getPlayer().getUUID();
    }

    // 将核心反馈交给当前来源，兼容控制台与命令方块
    private static Consumer<String> reply(CommandSourceStack source) {
        return message -> source.sendSuccess(() -> legacy(message), false);
    }

    // 执行目标集合的护甲三态覆写
    private static int armorCheck(CommandContext<CommandSourceStack> ctx, boolean targeted, String state) throws CommandSyntaxException {
        int override = switch (state) {
            case "enable" -> SoilState.ArmorOverride.ENABLE;
            case "disable" -> SoilState.ArmorOverride.DISABLE;
            default -> SoilState.ArmorOverride.FOLLOW;
        };
        CommandSourceStack source = ctx.getSource();
        DirtyShoeServer adapter = DirtyShoeServer.get(source.getServer());

        return adapter != null && adapter.core.commandArmorCheck(executor(source), targets(ctx, targeted), override, reply(source))
            ? Command.SINGLE_SUCCESS : 0;
    }

    // 解析百分比后由核心统一授权并修改目标集合
    private static int executeSet(CommandContext<CommandSourceStack> ctx, boolean coverage, boolean targeted) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        DirtyShoeServer adapter = DirtyShoeServer.get(source.getServer());
        OptionalDouble parsed = CommandInput.parsePercent(ctx.getNodes().stream().anyMatch(node -> node.getNode().getName().equals("value"))
            ? ctx.getArgument("value", String.class) : ctx.getNodes().get(3).getRange().get(ctx.getInput()));
        Collection<UUID> selected;

        if (adapter == null) return 0;
        if (parsed.isEmpty()) {
            source.sendFailure(legacy(DirtyMessages.invalidPercent(adapter.core.translator(executor(source)))));
            return 0;
        }
        selected = targets(ctx, targeted);
        return (coverage ? adapter.core.commandSetCoverage(executor(source), selected, parsed.getAsDouble(), reply(source))
            : adapter.core.commandSetConcentration(executor(source), selected, parsed.getAsDouble(), reply(source))) ? Command.SINGLE_SUCCESS : 0;
    }

    // 在执行前统一校验持续时长与等级
    private static int executeEffect(CommandContext<CommandSourceStack> ctx, boolean wet, int level, boolean hide, boolean targeted)
            throws CommandSyntaxException {
        return applyEffect(ctx, CommandInput.effect(wet, ctx.getArgument("seconds", String.class), level, hide), targeted);
    }

    // 对当前目标集合应用经过解析的效果参数
    private static int applyEffect(CommandContext<CommandSourceStack> ctx, CommandInput.Effect effect, boolean targeted)
            throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        DirtyShoeServer adapter = DirtyShoeServer.get(source.getServer());

        if (adapter == null) return 0;
        if (effect == null) {
            source.sendFailure(legacy(DirtyMessages.invalidDuration(adapter.core.translator(executor(source)))));
            return 0;
        }
        return adapter.core.commandEffect(executor(source), targets(ctx, targeted), effect.wet(), effect.level(), effect.seconds(),
            effect.hideParticles(), reply(source)) ? Command.SINGLE_SUCCESS : 0;
    }

    // 仅允许本机控制台绕过玩家会话检查
    private static int reload(CommandSourceStack source) {
        boolean console = isConsole(source);
        DirtyShoeServer adapter = console ? DirtyShoeServer.get(source.getServer()) : requireAdapter(source);

        if (adapter == null) return 0;
        return adapter.core.commandReload(console ? null : source.getPlayer().getUUID(), reply(source)) ? Command.SINGLE_SUCCESS : 0;
    }

    // 执行仅控制台可用的只读状态查询，输出会话数与已认证客户端数
    private static int status(CommandSourceStack source) {
        DirtyShoeServer adapter;

        if (!isConsole(source)) return 0;
        adapter = DirtyShoeServer.get(source.getServer());
        if (adapter == null) {
            source.sendFailure(Component.literal("DirtyShoe server is not running"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(
            "DirtyShoe: sessions=" + adapter.core.sessionCount()
                + ", authenticated=" + adapter.core.authenticatedCount()
        ), false);
        return Command.SINGLE_SUCCESS;
    }

    // 将传统 § 颜色代码文本解析为原版样式化消息组件
    public static Component legacy(String text) {
        char c;
        ChatFormatting format;
        Style style = Style.EMPTY;
        MutableComponent result = Component.empty();
        StringBuilder chunk = new StringBuilder();

        if (text == null || text.isEmpty()) return Component.empty();
        for (int i = 0; i < text.length(); i++) {
            c = text.charAt(i);
            if (c == '§' && i + 1 < text.length()) {
                if (chunk.length() > 0) {
                    result.append(Component.literal(chunk.toString()).setStyle(style));
                    chunk.setLength(0);
                }
                format = ChatFormatting.getByCode(text.charAt(++i));
                if (format != null) style = format == ChatFormatting.RESET ? Style.EMPTY : style.applyFormat(format);
            } else {
                chunk.append(c);
            }
        }
        if (chunk.length() > 0) result.append(Component.literal(chunk.toString()).setStyle(style));
        return result;
    }
}
