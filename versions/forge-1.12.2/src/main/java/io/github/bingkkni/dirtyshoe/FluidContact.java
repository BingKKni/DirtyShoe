package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.LegPixel;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.BlockSnow;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.init.Blocks;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.biome.BiomeColorHelper;
import net.minecraftforge.common.BiomeDictionary;

public final class FluidContact {
    public static final FluidContact EMPTY = new FluidContact();
    private static final BlockPos.MutableBlockPos SNOW_SCAN_POS = new BlockPos.MutableBlockPos();
    private static final BlockPos.MutableBlockPos QUERY_POS = new BlockPos.MutableBlockPos();
    private static final BlockPos.MutableBlockPos UP_POS = new BlockPos.MutableBlockPos();

    public final boolean[] water = new boolean[LegPixel.COUNT], lava = new boolean[LegPixel.COUNT], dirty = new boolean[LegPixel.COUNT];
    public final boolean[] snow = new boolean[LegPixel.COUNT];
    public int waterColor = 0x617b64;
    public boolean hasWater, hasLava, hasDirty, hasSnow;

    public static FluidContact sample(Minecraft mc, GroundRules rules, boolean moving) {
        EntityPlayerSP p = mc.player;
        if (p == null || mc.world == null) return EMPTY;
        boolean checkFluid = p.isInWater() || p.isInLava();
        boolean checkSnow = !p.isSpectator() && hasSnowNearby(mc.world, p.getEntityBoundingBox());
        if (!checkFluid && !checkSnow) return EMPTY;

        FluidContact result = new FluidContact();
        World world = mc.world;
        BlockPos.MutableBlockPos pos = QUERY_POS;
        BlockPos.MutableBlockPos upPos = UP_POS;

        double bodyYawRad = Math.toRadians(180.0 - p.renderYawOffset);
        double cosYaw = Math.cos(bodyYawRad), sinYaw = Math.sin(bodyYawRad);
        double limbSwing = p.limbSwing;
        double limbAmount = Math.min(p.limbSwingAmount, 1.0);
        double rightRotX = Math.cos(limbSwing * 0.6662) * 1.4 * limbAmount;
        double leftRotX = Math.cos(limbSwing * 0.6662 + Math.PI) * 1.4 * limbAmount;
        double sneakY = p.isSneaking() ? -0.125 : 0.0;
        double sneakZ = p.isSneaking() ? 4.0 / 16.0 : 0.0;
        double scale = 0.9375;
        double splash = (moving ? 2 : 1) / 16.0 * scale;

        int lastSnowX = Integer.MIN_VALUE, lastSnowY = Integer.MIN_VALUE, lastSnowZ = Integer.MIN_VALUE;
        double lastSnowTop = -1.0;

        int lastFx = Integer.MIN_VALUE, lastFy = Integer.MIN_VALUE, lastFz = Integer.MIN_VALUE;
        double lastFHeight = 0.0;
        int lastFKind = 0; // 0 = none, 1 = water, 2 = lava
        boolean lastFDirty = false;
        int lastFColor = 0;

        int lastSx = Integer.MIN_VALUE, lastSy = Integer.MIN_VALUE, lastSz = Integer.MIN_VALUE;
        double lastSHeight = 0.0;
        int lastSKind = 0;
        boolean lastSDirty = false;
        int lastSColor = 0;

        Biome lastBiome = null;
        boolean lastBiomeDirty = false;

        long red = 0, green = 0, blue = 0;
        int colors = 0;

        for (int leg = 0; leg < 2; leg++) {
            double pivotX = (leg == 0 ? -1.9 : 1.9) / 16.0;
            double pivotY = 12.0 / 16.0;
            double rotX = leg == 0 ? rightRotX : leftRotX;
            double cosX = Math.cos(rotX), sinX = Math.sin(rotX);
            for (int i = leg * LegPixel.PER_LEG; i < (leg + 1) * LegPixel.PER_LEG; i++) {
                LegPixel pixel = LegPixel.ALL.get(i);
                double lx = pixel.x() / 16.0;
                double ly = (12.0 - pixel.height()) / 16.0;
                double lz = pixel.z() / 16.0;
                double ry = ly * cosX - lz * sinX;
                double rz = ly * sinX + lz * cosX;
                double mx = -(lx + pivotX) * scale;
                double my = (1.501 - (ry + pivotY)) * scale + sneakY;
                double mz = (rz + sneakZ) * scale;
                double wx = mx * cosYaw + mz * sinYaw;
                double wz = -mx * sinYaw + mz * cosYaw;
                double x = p.posX + wx, y = p.posY + my, z = p.posZ + wz;
                int bx = MathHelper.floor(x), bz = MathHelper.floor(z);

                if (checkSnow) {
                    double sy = Math.max(y, p.posY + 1e-4);
                    int sby = MathHelper.floor(sy);
                    if (bx != lastSnowX || sby != lastSnowY || bz != lastSnowZ) {
                        lastSnowX = bx; lastSnowY = sby; lastSnowZ = bz;
                        IBlockState snowState = world.getBlockState(pos.setPos(bx, sby, bz));
                        lastSnowTop = snowState.getBlock() == Blocks.SNOW_LAYER
                            ? sby + snowState.getValue(BlockSnow.LAYERS).intValue() / 8.0
                            : -1.0;
                    }
                    if (lastSnowTop >= 0.0 && sy <= lastSnowTop) {
                        result.snow[i] = true;
                        result.hasSnow = true;
                    }
                }

                if (!checkFluid) continue;
                int by = MathHelper.floor(y);
                if (bx != lastFx || by != lastFy || bz != lastFz) {
                    lastFx = bx; lastFy = by; lastFz = bz;
                    IBlockState state = world.getBlockState(pos.setPos(bx, by, bz));
                    lastFHeight = fluidHeight(world, upPos, bx, by, bz, state);
                    if (lastFHeight <= 0.0) {
                        lastFKind = 0;
                    } else {
                        Material mat = state.getMaterial();
                        if (mat == Material.LAVA) {
                            lastFKind = 2;
                        } else if (mat == Material.WATER) {
                            lastFKind = 1;
                            Biome biome = world.getBiome(pos.setPos(bx, by, bz));
                            if (biome != lastBiome) {
                                lastBiome = biome;
                                lastBiomeDirty = isDirtyWaterBiome(biome, rules);
                            }
                            lastFDirty = lastBiomeDirty;
                            if (lastFDirty) {
                                lastFColor = BiomeColorHelper.getWaterColorAtPos(world, pos.setPos(bx, by, bz));
                            }
                        } else {
                            lastFKind = 0;
                        }
                    }
                }

                int hitKind = lastFKind;
                boolean hitDirty = lastFDirty;
                int hitColor = lastFColor;
                if (lastFHeight <= 0.0 || y > by + lastFHeight) {
                    int sby = MathHelper.floor(y - splash);
                    if (bx != lastSx || sby != lastSy || bz != lastSz) {
                        lastSx = bx; lastSy = sby; lastSz = bz;
                        IBlockState state = world.getBlockState(pos.setPos(bx, sby, bz));
                        lastSHeight = fluidHeight(world, upPos, bx, sby, bz, state);
                        if (lastSHeight <= 0.0) {
                            lastSKind = 0;
                        } else {
                            Material mat = state.getMaterial();
                            if (mat == Material.LAVA) {
                                lastSKind = 2;
                            } else if (mat == Material.WATER) {
                                lastSKind = 1;
                                Biome biome = world.getBiome(pos.setPos(bx, sby, bz));
                                if (biome != lastBiome) {
                                    lastBiome = biome;
                                    lastBiomeDirty = isDirtyWaterBiome(biome, rules);
                                }
                                lastSDirty = lastBiomeDirty;
                                if (lastSDirty) {
                                    lastSColor = BiomeColorHelper.getWaterColorAtPos(world, pos.setPos(bx, sby, bz));
                                }
                            } else {
                                lastSKind = 0;
                            }
                        }
                    }
                    if (lastSHeight <= 0.0) continue;
                    double top = sby + lastSHeight;
                    double edge = splash * (.6 + .4 * ((i * 37 % 101) / 100.0));
                    if (y > top + edge || y < sby) continue;
                    hitKind = lastSKind;
                    hitDirty = lastSDirty;
                    hitColor = lastSColor;
                }

                if (hitKind == 2) {
                    result.lava[i] = true;
                    result.hasLava = true;
                } else if (hitKind == 1) {
                    result.water[i] = true;
                    result.hasWater = true;
                    if (hitDirty) {
                        result.dirty[i] = true;
                        result.hasDirty = true;
                        red += hitColor >> 16 & 255;
                        green += hitColor >> 8 & 255;
                        blue += hitColor & 255;
                        colors++;
                    }
                }
            }
        }
        if (colors > 0) result.waterColor = (int) (red / colors) << 16 | (int) (green / colors) << 8 | (int) (blue / colors);
        return result;
    }

    private static boolean isDirtyWaterBiome(Biome biome, GroundRules rules) {
        ResourceLocation biomeId = biome.getRegistryName();
        String key = biomeId == null ? "" : biomeId.toString();
        return rules.dirtyWaterBiomes.contains(key) || BiomeDictionary.hasType(biome, BiomeDictionary.Type.SWAMP);
    }

    private static double fluidHeight(World world, BlockPos.MutableBlockPos upPos, int bx, int by, int bz, IBlockState state) {
        Material mat = state.getMaterial();
        if (mat != Material.WATER && mat != Material.LAVA) return 0;
        if (world.getBlockState(upPos.setPos(bx, by + 1, bz)).getMaterial() == mat) return 1.0;
        if (state.getBlock() instanceof BlockLiquid) {
            return 1.0 - BlockLiquid.getLiquidHeightPercent(state.getValue(BlockLiquid.LEVEL).intValue());
        }
        return 0.8889;
    }

    private static boolean hasSnowNearby(World level, AxisAlignedBB box) {
        int minX = MathHelper.floor(box.minX - .15), maxX = MathHelper.floor(box.maxX + .15);
        int minY = MathHelper.floor(box.minY - .05), maxY = MathHelper.floor(box.maxY);
        int minZ = MathHelper.floor(box.minZ - .15), maxZ = MathHelper.floor(box.maxZ + .15);
        BlockPos.MutableBlockPos pos = SNOW_SCAN_POS;
        for (int y = minY; y <= maxY; y++)
            for (int z = minZ; z <= maxZ; z++)
                for (int x = minX; x <= maxX; x++) {
                    if (level.getBlockState(pos.setPos(x, y, z)).getBlock() == Blocks.SNOW_LAYER) return true;
                }
        return false;
    }
}
