package io.github.bingkkni.dirtyshoe.bukkit;

import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics.Cell;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics.Medium;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import java.util.List;
import java.util.UUID;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.Lightable;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.Snow;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 用基础 API 模拟世界边界和玩家背包
class EnvironmentTest {
    // 同格切换介质后重新采样
    private static Cell sample(Environment environment, World world) {
        Cell cell = new Cell();

        environment.fill(world, 0, 10, 0, cell);
        return cell;
    }

    // 检查层高、容器内腔、流动水、含水方块和生物群系颜色
    @Test
    void media() {
        Environment environment = new Environment(new DirtyShoeConfig());
        World world = mock(World.class);
        Block block = mock(Block.class);
        Block above = mock(Block.class);
        Snow snow = mock(Snow.class);
        Levelled level = mock(Levelled.class);
        Lightable campfire = mock(Lightable.class);
        Waterlogged wet = mock(Waterlogged.class);
        Cell cell;

        when(world.getMaxHeight()).thenReturn(320);
        when(world.isChunkLoaded(0, 0)).thenReturn(true);
        when(world.getBlockAt(0, 10, 0)).thenReturn(block);
        when(block.getRelative(0, 1, 0)).thenReturn(above);
        when(above.getType()).thenReturn(Material.AIR);
        when(block.getType()).thenReturn(Material.SNOW);
        when(block.getBlockData()).thenReturn(snow);
        when(snow.getLayers()).thenReturn(3);
        when(snow.getMaximumLayers()).thenReturn(8);
        assertEquals(10.375, sample(environment, world).snowTop);
        when(block.getType()).thenReturn(Material.POWDER_SNOW);
        assertEquals(11, sample(environment, world).snowTop);
        when(block.getType()).thenReturn(Material.WATER_CAULDRON);
        when(block.getBlockData()).thenReturn(level);
        when(level.getLevel()).thenReturn(2);
        assertEquals(LegKinematics.cauldronTop(10, 2), sample(environment, world).fluidTop);
        when(block.getType()).thenReturn(Material.WATER);
        when(block.getBiome()).thenReturn(Biome.MANGROVE_SWAMP);
        cell = sample(environment, world);
        assertEquals(10 + 6.0 / 9, cell.fluidTop);
        assertEquals(0x3A7A6A, cell.waterColor);
        assertEquals(Medium.WATER | Medium.DIRTY_WATER, cell.fluid);
        when(block.getType()).thenReturn(Material.LAVA);
        assertEquals(Medium.LAVA, sample(environment, world).fluid);
        for (Material fire : List.of(Material.FIRE, Material.SOUL_FIRE)) {
            when(block.getType()).thenReturn(fire);
            assertEquals(11, sample(environment, world).fireTop);
        }
        when(block.getBlockData()).thenReturn(campfire);
        for (Material fire : List.of(Material.CAMPFIRE, Material.SOUL_CAMPFIRE)) {
            when(block.getType()).thenReturn(fire);
            when(campfire.isLit()).thenReturn(false);
            assertEquals(false, sample(environment, world).fire);
            when(campfire.isLit()).thenReturn(true);
            assertEquals(11, sample(environment, world).fireTop);
        }
        when(block.getType()).thenReturn(Material.OAK_SLAB);
        when(block.getBlockData()).thenReturn(wet);
        when(wet.isWaterlogged()).thenReturn(true);
        when(block.getBiome()).thenReturn(Biome.PLAINS);
        when(above.getType()).thenReturn(Material.WATER);
        assertEquals(11, sample(environment, world).fluidTop);
        assertEquals(Medium.WATER, sample(environment, world).fluid);
    }

    // 注册名、世界名及默认环境顺序与降雨边界
    @Test
    void worlds() {
        DirtyShoeConfig config = new DirtyShoeConfig();
        Environment environment = new Environment(config);
        World world = mock(World.class);
        Location loc = mock(Location.class);
        Block block = mock(Block.class);

        when(world.getKey()).thenReturn(new NamespacedKey("custom", "lobby"));
        when(world.getName()).thenReturn("lobby");
        when(world.getEnvironment()).thenReturn(World.Environment.NETHER);
        assertEquals(0.65, environment.climate(world).dry);
        config.dimensions.put("lobby", new DirtyShoeConfig.DimensionClimate(0.5, 0));
        assertEquals(0.5, environment.climate(world).wet);
        config.dimensions.put("custom:lobby", new DirtyShoeConfig.DimensionClimate(0.8, 0));
        assertEquals(0.8, environment.climate(world).wet);
        when(world.hasStorm()).thenReturn(true);
        assertEquals(0, Environment.rain(world, loc, null));
        when(world.getEnvironment()).thenReturn(World.Environment.NORMAL);
        when(loc.getBlock()).thenReturn(block);
        when(block.getTemperature()).thenReturn(0.8);
        when(block.getHumidity()).thenReturn(0.5);
        when(block.getBiome()).thenReturn(Biome.PLAINS);
        assertEquals(0.75, Environment.rain(world, loc, null));
        when(world.isThundering()).thenReturn(true);
        assertEquals(1, Environment.rain(world, loc, null));
        when(block.getBiome()).thenReturn(Biome.DESERT);
        assertEquals(0, Environment.rain(world, loc, null));
        when(block.getBiome()).thenReturn(Biome.PLAINS);
        when(world.getHighestBlockYAt(0, 0, HeightMap.MOTION_BLOCKING)).thenReturn(5);
        assertEquals(0, Environment.rain(world, loc, null));
    }

    // 构造独立元数据副本
    private static ItemStack boots(String id) {
        ItemStack item = mock(ItemStack.class);
        ItemMeta meta = mock(ItemMeta.class);
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        NamespacedKey key = new NamespacedKey("dirtyshoe", "id");

        when(item.getType()).thenReturn(Material.DIAMOND_BOOTS);
        when(item.hasItemMeta()).thenReturn(true);
        when(item.getItemMeta()).thenReturn(meta);
        when(item.setItemMeta(meta)).thenReturn(true);
        when(meta.getPersistentDataContainer()).thenReturn(data);
        when(data.has(key, PersistentDataType.STRING)).thenReturn(true);
        when(data.get(key, PersistentDataType.STRING)).thenReturn(id);
        return item;
    }

    // 跨玩家穿戴优先，冻结期间禁止清除背包和光标副本
    @Test
    void duplicates() {
        String id = UUID.randomUUID().toString();
        DirtyShoeServerCore core = mock(DirtyShoeServerCore.class);
        Player owner = mock(Player.class);
        Player other = mock(Player.class);
        PlayerInventory worn = mock(PlayerInventory.class);
        PlayerInventory bag = mock(PlayerInventory.class);
        ItemStack original = boots(id);
        ItemStack copy = boots(id);
        ItemStack cursor = boots(id);

        when(owner.getUniqueId()).thenReturn(UUID.randomUUID());
        when(other.getUniqueId()).thenReturn(UUID.randomUUID());
        when(owner.getInventory()).thenReturn(worn);
        when(other.getInventory()).thenReturn(bag);
        when(worn.getItem(36)).thenReturn(original);
        when(bag.getSize()).thenReturn(41);
        when(bag.getItem(0)).thenReturn(copy);
        when(other.getItemOnCursor()).thenReturn(cursor);
        when(core.isArmorUnavailable(id)).thenReturn(true);
        new ArmorItems().deduplicate(core, List.of(other, owner), 1);
        verify(bag, never()).setItem(0, copy);
        verify(other, never()).setItemOnCursor(cursor);
        when(core.isArmorUnavailable(id)).thenReturn(false);
        new ArmorItems().deduplicate(core, List.of(other, owner), 1);
        verify(bag).setItem(0, copy);
        verify(other).setItemOnCursor(cursor);
        verify(worn, never()).setItem(36, original);
    }

    // 元数据拒绝写回时不能向核心报告清除成功
    @Test
    void clearRejectedByItem() {
        DirtyShoeServerCore core = mock(DirtyShoeServerCore.class);
        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        ItemStack item = boots(UUID.randomUUID().toString());

        when(player.getInventory()).thenReturn(inventory);
        when(inventory.getItem(EquipmentSlot.FEET)).thenReturn(item);
        when(item.setItemMeta(item.getItemMeta())).thenReturn(false);
        assertNull(ArmorItems.edit(core, player, DirtyShoeServerCore.Slot.BOOTS, false));
        verify(inventory, never()).setItem(EquipmentSlot.FEET, item);
    }

    // 其他插件移动物品却没有触发背包事件时，旧索引不能清掉唯一真品
    @Test
    void staleInventoryIndex() {
        String key = UUID.randomUUID().toString();
        DirtyShoeServerCore core = mock(DirtyShoeServerCore.class);
        ArmorItems items = new ArmorItems();
        Player source = mock(Player.class);
        Player target = mock(Player.class);
        PlayerInventory first = mock(PlayerInventory.class);
        PlayerInventory second = mock(PlayerInventory.class);
        ItemStack original = boots(key);

        when(source.getUniqueId()).thenReturn(new UUID(0, 1));
        when(target.getUniqueId()).thenReturn(new UUID(0, 2));
        when(source.getInventory()).thenReturn(first);
        when(target.getInventory()).thenReturn(second);
        when(first.getSize()).thenReturn(41);
        when(second.getSize()).thenReturn(41);
        when(first.getItem(0)).thenReturn(original);
        items.deduplicate(core, List.of(source), 1);
        when(first.getItem(0)).thenReturn(null);
        when(second.getItem(0)).thenReturn(original);
        items.deduplicate(core, List.of(source, target), 2);
        verify(second, never()).setItem(0, original);
    }
}
