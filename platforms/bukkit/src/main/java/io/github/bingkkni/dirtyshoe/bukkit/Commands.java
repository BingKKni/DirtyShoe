package io.github.bingkkni.dirtyshoe.bukkit;

import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.CommandMinecart;

// 原版目标解析留在平台层，授权与状态修改统一交给核心
final class Commands implements TabExecutor {
    private final DirtyShoeServerCore core;

    // 绑定当前服务端核心
    Commands(BukkitBridge bridge) {
        core = bridge.core;
    }

    // 状态查询只向本地和远程控制台开放
    private static boolean console(CommandSender sender) {
        return sender instanceof ConsoleCommandSender || sender instanceof RemoteConsoleCommandSender;
    }

    // 玩家来源必须对应在线真人，其他来源没有自身目标
    private static UUID executor(CommandSender sender) {
        return sender instanceof Player player && BukkitBridge.real(player) ? player.getUniqueId() : null;
    }

    // 管理员命令方块与矿车可使用目标设置，其他非玩家来源不放行
    private static boolean administrative(CommandSender sender, DirtyPermission permission) {
        if (console(sender)) return true;
        if (!(sender instanceof BlockCommandSender || sender instanceof CommandMinecart)) return false;
        if (sender.isPermissionSet(permission.node)) return sender.hasPermission(permission.node);
        if (sender.isPermissionSet(DirtyPermission.Const.WILDCARD_NODE)) return sender.hasPermission(DirtyPermission.Const.WILDCARD_NODE);
        return sender.isOp() || sender.hasPermission(permission.node);
    }

    // 基础节点和他人节点均可进入分支，核心按解析后的实际目标复核
    private boolean allowed(CommandSender sender, DirtyPermission base, DirtyPermission others) {
        UUID id = executor(sender);

        return id == null ? administrative(sender, others) : core.hasPermission(id, base) || core.hasPermission(id, others);
    }

    // 使用执行者语言输出参数错误和目标错误
    private void message(CommandSender sender, String key) {
        sender.sendMessage(core.translator(executor(sender)).tr(key));
    }

    // 原版选择器仅保留在线真人，玩家名严格精确匹配
    private List<UUID> resolve(CommandSender sender, String token) {
        Player player;
        List<UUID> targets;

        try {
            if (token.startsWith("@")) {
                targets = Bukkit.selectEntities(sender, token).stream().filter(Player.class::isInstance)
                    .map(Player.class::cast).filter(BukkitBridge::real).map(Entity::getUniqueId).distinct().toList();
            } else {
                player = Bukkit.getPlayerExact(token);
                targets = BukkitBridge.real(player) ? List.of(player.getUniqueId()) : List.of();
            }
        } catch (IllegalArgumentException ex) {
            message(sender, "dirtyshoe.command.invalid_syntax");
            return null;
        }
        if (targets.isEmpty()) message(sender, "dirtyshoe.command.no_targets");
        return targets.isEmpty() ? null : targets;
    }

    // 区分自身和目标参数布局，再派发到共享核心
    private void set(CommandSender sender, String[] args) {
        int offset;
        int override;
        boolean targeted;
        UUID id = executor(sender);
        List<UUID> targets;
        String[] normalized;
        CommandInput.Effect effect;
        DirtyPermission base;
        DirtyPermission others;

        if (args.length < 3) {
            message(sender, "dirtyshoe.command.invalid_syntax");
            return;
        }
        base = switch (args[1]) {
            case "armorcheck" -> DirtyPermission.ARMOR_CHECK;
            case "coverage", "concentration" -> DirtyPermission.SET;
            case "effect" -> DirtyPermission.EFFECT;
            default -> null;
        };
        if (base == null) {
            message(sender, "dirtyshoe.command.invalid_syntax");
            return;
        }
        others = switch (base) {
            case ARMOR_CHECK -> DirtyPermission.ARMOR_CHECK_OTHERS;
            case EFFECT -> DirtyPermission.EFFECT_OTHERS;
            default -> DirtyPermission.SET_OTHERS;
        };
        if (!allowed(sender, base, others)) {
            message(sender, "dirtyshoe.command.denied");
            return;
        }
        targeted = args[1].equals("effect") ? args.length >= 4 && List.of("wet", "dry").contains(args[3])
            || !List.of("wet", "dry").contains(args[2]) : args.length >= 4;
        offset = targeted ? 3 : 2;
        if (!targeted && id == null) {
            message(sender, "dirtyshoe.command.player_only");
            return;
        }
        targets = targeted ? resolve(sender, args[2]) : List.of(id);
        if (targets == null) return;
        if (args[1].equals("effect")) {
            normalized = new String[args.length - (targeted ? 1 : 0)];
            normalized[0] = "set";
            normalized[1] = "effect";
            System.arraycopy(args, offset, normalized, 2, args.length - offset);
            effect = CommandInput.parseEffect(normalized);
            if (effect == null) message(sender, "dirtyshoe.command.invalid_syntax");
            else core.commandEffect(id, targets, effect.wet(), effect.level(), effect.seconds(), effect.hideParticles(), sender::sendMessage);
            return;
        }
        if (args.length != offset + 1) {
            message(sender, "dirtyshoe.command.invalid_syntax");
            return;
        }
        switch (args[1]) {
            case "armorcheck" -> {
                override = switch (args[offset]) {
                    case "enable" -> SoilState.ArmorOverride.ENABLE;
                    case "disable" -> SoilState.ArmorOverride.DISABLE;
                    case "default" -> SoilState.ArmorOverride.FOLLOW;
                    default -> -1;
                };
                core.commandArmorCheck(id, targets, override, sender::sendMessage);
            }
            case "coverage" -> core.commandSetCoverage(id, targets, CommandInput.parsePercent(args[offset]).orElse(Double.NaN), sender::sendMessage);
            case "concentration" -> core.commandSetConcentration(id, targets, CommandInput.parsePercent(args[offset]).orElse(Double.NaN), sender::sendMessage);
            default -> message(sender, "dirtyshoe.command.invalid_syntax");
        }
    }

    // 控制台和命令方块的反馈回到实际执行源
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        UUID id = executor(sender);

        if (args.length > 0 && args[0].equals("set")) set(sender, args);
        else if (console(sender) && args.length == 1 && args[0].equals("status")) {
            sender.sendMessage("DirtyShoe sessions: " + core.sessionCount() + ", authenticated: " + core.authenticatedCount());
        } else if (args.length == 1 && args[0].equals("reload") && (console(sender) || id != null)) {
            core.commandReload(id, sender::sendMessage);
        } else if (id != null) core.command(id, args);
        else message(sender, "dirtyshoe.command.player_only");
        return true;
    }

    // 按执行者权限构建设置菜单
    private List<String> settings(CommandSender sender) {
        List<String> names = new ArrayList<>();

        if (allowed(sender, DirtyPermission.ARMOR_CHECK, DirtyPermission.ARMOR_CHECK_OTHERS)) names.add("armorcheck");
        if (allowed(sender, DirtyPermission.SET, DirtyPermission.SET_OTHERS)) names.addAll(List.of("coverage", "concentration"));
        if (allowed(sender, DirtyPermission.EFFECT, DirtyPermission.EFFECT_OTHERS)) names.add("effect");
        return names;
    }

    // 仅具备他人权限时补全其他玩家和全体选择器
    private List<String> targetSuggestions(CommandSender sender, DirtyPermission others) {
        UUID id = executor(sender);
        List<String> choices = new ArrayList<>();

        if (id == null ? administrative(sender, others) : core.hasPermission(id, others)) {
            choices.addAll(List.of("@a", "@p", "@r", "@s"));
            Bukkit.getOnlinePlayers().stream().filter(BukkitBridge::real).map(Player::getName).forEach(choices::add);
        } else if (id != null) {
            choices.add("@s");
            choices.add(((Player) sender).getName());
        }
        return choices;
    }

    // 校验等级补全的前置词元，避免为非法输入提供后续参数
    private static boolean validLevel(String token) {
        int level;

        try {
            level = Integer.parseInt(token);
            return level >= CommandInput.Const.MIN_LEVEL && level <= CommandInput.Const.MAX_LEVEL;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    // 按目标布局补全值，隐藏所有无权或不适用于执行源的分支
    private List<String> suggestions(CommandSender sender, String[] args) {
        int offset;
        UUID id = executor(sender);
        List<String> root = new ArrayList<>();
        List<String> options = settings(sender);
        List<String> values;
        DirtyPermission others;

        if (args.length == 1) {
            if (id != null && core.hasPermission(id, DirtyPermission.HELP)) root.add("help");
            if (id != null && core.hasPermission(id, DirtyPermission.CURRENT)) root.add("current");
            if (!options.isEmpty()) root.add("set");
            if (console(sender) || id != null && core.hasPermission(id, DirtyPermission.RELOAD)) root.add("reload");
            if (console(sender)) root.add("status");
            return root;
        }
        if (!args[0].equals("set")) return List.of();
        if (args.length == 2) return options;
        if (!options.contains(args[1])) return List.of();
        others = switch (args[1]) {
            case "armorcheck" -> DirtyPermission.ARMOR_CHECK_OTHERS;
            case "effect" -> DirtyPermission.EFFECT_OTHERS;
            default -> DirtyPermission.SET_OTHERS;
        };
        values = switch (args[1]) {
            case "armorcheck" -> List.of("enable", "disable", "default");
            case "effect" -> List.of("wet", "dry");
            default -> CommandInput.Const.PERCENT_SUGGESTIONS;
        };
        if (args.length == 3) {
            root.addAll(targetSuggestions(sender, others));
            if (id != null) root.addAll(values);
            return root;
        }
        if (args[1].equals("effect") && args.length == 4 && values.contains(args[2])) {
            if (id != null) root.addAll(CommandInput.Const.DURATION_SUGGESTIONS);
            if (id == null || core.hasPermission(id, others) || args[2].equalsIgnoreCase(((Player) sender).getName())) root.addAll(values);
            return root;
        }
        offset = args[1].equals("effect") && values.contains(args[2]) && !values.contains(args[3]) ? 2 : 3;
        if (offset == 2 && id == null) return List.of();
        if (offset == 3 && id != null && !core.hasPermission(id, others)
                && !args[2].equals("@s") && !args[2].equalsIgnoreCase(((Player) sender).getName())) return List.of();
        if (offset == 3 && args.length == 4) return values;
        if (!args[1].equals("effect") || args.length <= offset || !List.of("wet", "dry").contains(args[offset])) return List.of();
        if (args.length == offset + 2) return CommandInput.Const.DURATION_SUGGESTIONS;
        if (CommandInput.parseDuration(args[offset + 1]).isEmpty()) return List.of();
        if (args.length == offset + 3) return CommandInput.Const.LEVEL_SUGGESTIONS.stream().map(String::valueOf).toList();
        return args.length == offset + 4 && validLevel(args[offset + 2]) ? List.of("true", "false") : List.of();
    }

    // 对当前输入前缀进行忽略大小写的筛选
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        String prefix;

        if (args.length == 0) return List.of();
        prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        return suggestions(sender, args).stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(prefix)).distinct().toList();
    }
}
