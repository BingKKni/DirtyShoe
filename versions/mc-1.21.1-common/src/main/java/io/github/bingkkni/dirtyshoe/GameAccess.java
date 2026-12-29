package io.github.bingkkni.dirtyshoe;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ItemStack;

// 隔离 1.21.1 的资源键、物品组件与服务端权限接口，仅依赖双端可用的游戏类型
public final class GameAccess {
    private GameAccess() {}

    // 创建包含命名空间的资源标识
    public static ResourceLocation id(String namespace, String path) {
        return ResourceLocation.fromNamespaceAndPath(namespace, path);
    }

    // 提取维度和群系等注册项的完整资源名称
    public static String name(ResourceKey<?> key) {
        return key.location().toString();
    }

    // 按 1.21.1 护甲物品声明的穿戴槽位识别靴子和护腿
    public static boolean eligible(ItemStack stack) {
        EquipmentSlot slot;

        if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof ArmorItem armor)) return false;
        slot = armor.getEquipmentSlot();
        return slot == EquipmentSlot.FEET || slot == EquipmentSlot.LEGS;
    }

    // 校验物品堆是否为合法护甲且声明槽位严格匹配目标穿戴槽
    public static boolean eligibleForSlot(ItemStack stack, EquipmentSlot slot) {
        return (slot == EquipmentSlot.FEET || slot == EquipmentSlot.LEGS)
            && stack != null && !stack.isEmpty()
            && stack.getItem() instanceof ArmorItem armor
            && armor.getEquipmentSlot() == slot;
    }

    // 缺失或类型错误的护甲标识视为未分配
    public static String armorId(CompoundTag tag, String key) {
        return tag.getString(key);
    }

    // 1.21.1 潜行时腿部仍采用旧版旋转支点
    public static boolean legacyCrouchPivot() {
        return true;
    }

    // 临时选择器来源只在本模组已授权的目标解析中使用
    public static CommandSourceStack selectorSource(CommandSourceStack source) {
        return source.withPermission(2);
    }

    // 查询非玩家来源的原版管理权限
    public static boolean isGameMaster(CommandSourceStack source) {
        return source.hasPermission(2);
    }

    // 判断是否拥有游戏管理员命令权限
    public static boolean isGameMaster(ServerPlayer player) {
        return player.hasPermissions(Commands.LEVEL_GAMEMASTERS);
    }

    // 核对集成服务器房主身份
    public static boolean isOwner(MinecraftServer server, ServerPlayer player) {
        return server.isSingleplayerOwner(player.getGameProfile());
    }
}
