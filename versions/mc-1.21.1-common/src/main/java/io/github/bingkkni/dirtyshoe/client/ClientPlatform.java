package io.github.bingkkni.dirtyshoe.client;

import java.nio.file.Path;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ArmorMaterial;
import net.minecraft.world.item.ItemStack;

// 1.21.1 各加载器客户端差异抽象接口（隔离目录获取、发包方式与模组护甲贴图钩子）
public interface ClientPlatform {
    // 获取模组配置目录路径
    Path configDir();

    // 获取游戏运行根目录路径
    Path gameDir();

    // 检查当前客户端连接是否支持向服务端发送 DirtyShoe 包
    boolean canSendToServer();

    // 向服务端发送编码后的协议字节
    void sendToServer(byte[] payload);

    // 解析最终生效的护甲贴图路径（NeoForge 可经由 ClientHooks 适配模组自定义护甲贴图）
    ResourceLocation resolveArmorTexture(LivingEntity entity, ItemStack stack, ArmorMaterial.Layer layer, EquipmentSlot slot);
}
