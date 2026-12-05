package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.LegPixel;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.BlockSnow;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.init.Blocks;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.BlockPos;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeColorHelper;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.common.BiomeDictionary;

public final class FluidContact {
    public static final FluidContact EMPTY = new FluidContact();
    private static final int CACHE_SIZE = 16;
    private static final int CACHE_MASK = CACHE_SIZE - 1;
    private static final BlockPos.MutableBlockPos QUERY_POS = new BlockPos.MutableBlockPos();
    private static final BlockPos.MutableBlockPos UP_POS = new BlockPos.MutableBlockPos();
    private static final BlockPos.MutableBlockPos SNOW_SCAN_POS = new BlockPos.MutableBlockPos();

    private static int sampleGeneration;
    private static final int[] fGen = new int[CACHE_SIZE], fxCache = new int[CACHE_SIZE], fyCache = new int[CACHE_SIZE], fzCache = new int[CACHE_SIZE];
    private static final int[] fKind = new int[CACHE_SIZE], fColor = new int[CACHE_SIZE];
    private static final double[] fHeight = new double[CACHE_SIZE];
    private static final boolean[] fDirty = new boolean[CACHE_SIZE];

    private static final int[] sGen = new int[CACHE_SIZE], sxCache = new int[CACHE_SIZE], syCache = new int[CACHE_SIZE], szCache = new int[CACHE_SIZE];
    private static final double[] sTop = new double[CACHE_SIZE];

    public final boolean[] water = new boolean[LegPixel.COUNT], lava = new boolean[LegPixel.COUNT], dirty = new boolean[LegPixel.COUNT];
    public final boolean[] snow = new boolean[LegPixel.COUNT];
    public int waterColor = 0x617b64;
    public boolean hasWater, hasLava, hasDirty, hasSnow;

    public static FluidContact sample(Minecraft mc, GroundRules rules, boolean moving) {
        EntityPlayerSP p = mc.thePlayer;
        if (p == null || mc.theWorld == null) return EMPTY;
        boolean checkFluid = p.isInWater() || p.isInLava();
        boolean checkSnow = !p.isSpectator() && hasSnowNearby(mc.theWorld, p.getEntityBoundingBox());
        if (!checkFluid && !checkSnow) return EMPTY;

        FluidContact result = new FluidContact();
        int gen = ++sampleGeneration;
        if (gen == 0) {
            java.util.Arrays.fill(fGen, 0);
            java.util.Arrays.fill(sGen, 0);
            gen = ++sampleGeneration;
        }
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
        double minSampleY = p.posY + 1e-4;
        long red = 0, green = 0, blue = 0; int colors = 0;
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
                int bx = MathHelper.floor_double(x);
                int bz = MathHelper.floor_double(z);
                if (checkSnow) {
                    double sy = Math.max(y, minSampleY);
                    int syi = MathHelper.floor_double(sy);
                    double snowTopY = querySnowTop(mc.theWorld, gen, bx, syi, bz);
                    if (snowTopY >= 0 && sy <= snowTopY) {
                        result.snow[i] = true; result.hasSnow = true;
                    }
                }
                if (!checkFluid) continue;
                double fy = Math.max(y, minSampleY);
                int by = MathHelper.floor_double(fy);
                int slot = queryFluidSlot(mc.theWorld, rules, gen, bx, by, bz);
                double height = fHeight[slot];
                if (height <= 0 || fy > by + height) {
                    int sby = MathHelper.floor_double(fy - splash);
                    if (sby != by) {
                        slot = queryFluidSlot(mc.theWorld, rules, gen, bx, sby, bz);
                        height = fHeight[slot];
                    }
                    if (height <= 0) continue;
                    double top = sby + height;
                    double edge = splash * (.6 + .4 * ((i * 37 % 101) / 100.0));
                    if (fy > top + edge || fy < sby) continue;
                }
                int kind = fKind[slot];
                if (kind == 2) {
                    result.lava[i] = true; result.hasLava = true;
                } else if (kind == 1) {
                    result.water[i] = true; result.hasWater = true;
                    if (fDirty[slot]) {
                        result.dirty[i] = true; result.hasDirty = true;
                        int c = fColor[slot];
                        red += c >> 16 & 255; green += c >> 8 & 255; blue += c & 255; colors++;
                    }
                }
            }
        }
        if (colors > 0) result.waterColor = (int) (red / colors) << 16 | (int) (green / colors) << 8 | (int) (blue / colors);
        return result;
    }

    private static double querySnowTop(World world, int gen, int bx, int by, int bz) {
        int slot = ((bx * 73428767) ^ (by * 912931) ^ (bz * 433494437)) & CACHE_MASK;
        if (sGen[slot] == gen && sxCache[slot] == bx && syCache[slot] == by && szCache[slot] == bz) {
            return sTop[slot];
        }
        sGen[slot] = gen; sxCache[slot] = bx; syCache[slot] = by; szCache[slot] = bz;
        IBlockState block = world.getBlockState(QUERY_POS.set(bx, by, bz));
        double top = block.getBlock() == Blocks.snow_layer ? by + block.getValue(BlockSnow.LAYERS) / 8.0 : -1.0;
        sTop[slot] = top;
        return top;
    }

    private static int queryFluidSlot(World world, GroundRules rules, int gen, int bx, int by, int bz) {
        int slot = ((bx * 73428767) ^ (by * 912931) ^ (bz * 433494437)) & CACHE_MASK;
        if (fGen[slot] == gen && fxCache[slot] == bx && fyCache[slot] == by && fzCache[slot] == bz) {
            return slot;
        }
        fGen[slot] = gen; fxCache[slot] = bx; fyCache[slot] = by; fzCache[slot] = bz;
        IBlockState state = world.getBlockState(QUERY_POS.set(bx, by, bz));
        Material mat = state.getBlock().getMaterial();
        if (mat != Material.water && mat != Material.lava) {
            fHeight[slot] = 0.0; fKind[slot] = 0; fDirty[slot] = false; fColor[slot] = 0;
            return slot;
        }
        double h;
        if (world.getBlockState(UP_POS.set(bx, by + 1, bz)).getBlock().getMaterial() == mat) {
            h = 1.0;
        } else if (state.getBlock() instanceof BlockLiquid) {
            h = 1.0 - BlockLiquid.getLiquidHeightPercent(state.getValue(BlockLiquid.LEVEL));
        } else {
            h = 0.8889;
        }
        fHeight[slot] = h;
        if (mat == Material.lava) {
            fKind[slot] = 2; fDirty[slot] = false; fColor[slot] = 0;
        } else {
            fKind[slot] = 1;
            QUERY_POS.set(bx, by, bz);
            BiomeGenBase biome = world.getBiomeGenForCoords(QUERY_POS);
            String biomeName = (biome == null || biome.biomeName == null) ? "" : biome.biomeName.toLowerCase(java.util.Locale.ROOT);
            if (biome != null && (rules.dirtyWaterBiomes.contains(biomeName)
                    || BiomeDictionary.isBiomeOfType(biome, BiomeDictionary.Type.SWAMP)
                    || biomeName.contains("swamp"))) {
                fDirty[slot] = true;
                fColor[slot] = BiomeColorHelper.getWaterColorAtPos(world, QUERY_POS);
            } else {
                fDirty[slot] = false; fColor[slot] = 0;
            }
        }
        return slot;
    }

    private static boolean hasSnowNearby(World level, AxisAlignedBB box) {
        int minX = MathHelper.floor_double(box.minX - .15), maxX = MathHelper.floor_double(box.maxX + .15);
        int minY = MathHelper.floor_double(box.minY - .05), maxY = MathHelper.floor_double(box.maxY);
        int minZ = MathHelper.floor_double(box.minZ - .15), maxZ = MathHelper.floor_double(box.maxZ + .15);
        for (int y = minY; y <= maxY; y++)
            for (int z = minZ; z <= maxZ; z++)
                for (int x = minX; x <= maxX; x++) {
                    if (level.getBlockState(SNOW_SCAN_POS.set(x, y, z)).getBlock() == Blocks.snow_layer) return true;
                }
        return false;
    }
}
