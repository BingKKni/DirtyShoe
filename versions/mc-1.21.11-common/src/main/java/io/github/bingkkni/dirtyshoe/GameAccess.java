package io.github.bingkkni.dirtyshoe;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.equipment.Equippable;

// 隔离 1.21.11 的资源键、物品组件与服务端权限接口，仅依赖双端可用的游戏类型
public final class GameAccess {
    private GameAccess() {}

    // 创建包含命名空间的资源标识
    public static Identifier id(String namespace, String path) {
        return Identifier.fromNamespaceAndPath(namespace, path);
    }

    // 提取维度和群系等注册项的完整资源名称
    public static String name(ResourceKey<?> key) {
        return key.identifier().toString();
    }

    // 判断物品堆是否为具备装备模型资源的靴子或护腿
    public static boolean eligible(ItemStack stack) {
        Equippable eq;

        if (stack == null || stack.isEmpty()) return false;
        eq = stack.get(DataComponents.EQUIPPABLE);
        return eq != null && eq.assetId().isPresent() && (eq.slot() == EquipmentSlot.FEET || eq.slot() == EquipmentSlot.LEGS);
    }

    // 校验物品堆是否为具备模型资源且声明槽位严格匹配目标穿戴槽的护甲
    public static boolean eligibleForSlot(ItemStack stack, EquipmentSlot slot) {
        Equippable eq;

        if ((slot != EquipmentSlot.FEET && slot != EquipmentSlot.LEGS) || stack == null || stack.isEmpty()) return false;
        eq = stack.get(DataComponents.EQUIPPABLE);
        return eq != null && eq.assetId().isPresent() && eq.slot() == slot;
    }

    // 缺失或类型错误的护甲标识视为未分配
    public static String armorId(CompoundTag tag, String key) {
        return tag.getStringOr(key, "");
    }

    // 1.21.11 潜行时腿部采用新版旋转支点
    public static boolean legacyCrouchPivot() {
        return false;
    }

    // 临时选择器来源只在本模组已授权的目标解析中使用
    public static CommandSourceStack selectorSource(CommandSourceStack source) {
        return source.withPermission(source.permissions().union(permission -> permission.equals(Permissions.COMMANDS_ENTITY_SELECTORS)));
    }

    // 查询非玩家来源的原版管理权限
    public static boolean isGameMaster(CommandSourceStack source) {
        return source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
    }

    // 判断是否拥有游戏管理员命令权限
    public static boolean isGameMaster(ServerPlayer player) {
        return player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
    }

    // 核对集成服务器房主身份
    public static boolean isOwner(MinecraftServer server, ServerPlayer player) {
        return server.isSingleplayerOwner(player.nameAndId());
    }
}
