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
    public final boolean[] water = new boolean[LegPixel.COUNT], lava = new boolean[LegPixel.COUNT], dirty = new boolean[LegPixel.COUNT];
    public final boolean[] snow = new boolean[LegPixel.COUNT];
    public int waterColor = 0x617b64;
    public boolean hasWater, hasLava, hasDirty, hasSnow;

    public static FluidContact sample(Minecraft mc, GroundRules rules, boolean moving) {
        FluidContact result = new FluidContact();
        EntityPlayerSP p = mc.thePlayer;
        if (p == null || mc.theWorld == null) return result;
        boolean checkFluid = p.isInWater() || p.isInLava();
        boolean checkSnow = !p.isSpectator() && hasSnowNearby(mc.theWorld, p.getEntityBoundingBox());
        if (!checkFluid && !checkSnow) return result;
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
                if (checkSnow) {
                    double sy = Math.max(y, p.posY + 1e-4);
                    BlockPos snowPos = new BlockPos(MathHelper.floor_double(x), MathHelper.floor_double(sy), MathHelper.floor_double(z));
                    IBlockState block = mc.theWorld.getBlockState(snowPos);
                    if (block.getBlock() == Blocks.snow_layer && sy <= snowPos.getY() + block.getValue(BlockSnow.LAYERS) / 8.0) {
                        result.snow[i] = true; result.hasSnow = true;
                    }
                }
                if (!checkFluid) continue;
                BlockPos pos = new BlockPos(MathHelper.floor_double(x), MathHelper.floor_double(y), MathHelper.floor_double(z));
                IBlockState state = mc.theWorld.getBlockState(pos);
                double height = fluidHeight(mc.theWorld, pos, state);
                if (height <= 0 || y > pos.getY() + height) {
                    pos = new BlockPos(MathHelper.floor_double(x), MathHelper.floor_double(y - splash), MathHelper.floor_double(z));
                    state = mc.theWorld.getBlockState(pos);
                    height = fluidHeight(mc.theWorld, pos, state);
                    if (height <= 0) continue;
                    double top = pos.getY() + height;
                    double edge = splash * (.6 + .4 * ((i * 37 % 101) / 100.0));
                    if (y > top + edge || y < pos.getY()) continue;
                }
                Material mat = state.getBlock().getMaterial();
                if (mat == Material.lava) { result.lava[i] = true; result.hasLava = true; }
                else if (mat == Material.water) {
                    result.water[i] = true; result.hasWater = true;
                    BiomeGenBase biome = mc.theWorld.getBiomeGenForCoords(pos);
                    String biomeName = biome.biomeName == null ? "" : biome.biomeName.toLowerCase(java.util.Locale.ROOT);
                    if (rules.dirtyWaterBiomes.contains(biomeName) || BiomeDictionary.isBiomeOfType(biome, BiomeDictionary.Type.SWAMP) || biomeName.contains("swamp")) {
                        result.dirty[i] = true; result.hasDirty = true;
                        int c = BiomeColorHelper.getWaterColorAtPos(mc.theWorld, pos);
                        red += c >> 16 & 255; green += c >> 8 & 255; blue += c & 255; colors++;
                    }
                }
            }
        }
        if (colors > 0) result.waterColor = (int) (red / colors) << 16 | (int) (green / colors) << 8 | (int) (blue / colors);
        return result;
    }

    private static double fluidHeight(World world, BlockPos pos, IBlockState state) {
        Material mat = state.getBlock().getMaterial();
        if (mat != Material.water && mat != Material.lava) return 0;
        if (world.getBlockState(pos.up()).getBlock().getMaterial() == mat) return 1.0;
        if (state.getBlock() instanceof BlockLiquid) {
            return 1.0 - BlockLiquid.getLiquidHeightPercent(state.getValue(BlockLiquid.LEVEL));
        }
        return 0.8889;
    }

    private static boolean hasSnowNearby(World level, AxisAlignedBB box) {
        int minX = MathHelper.floor_double(box.minX - .15), maxX = MathHelper.floor_double(box.maxX + .15);
        int minY = MathHelper.floor_double(box.minY - .05), maxY = MathHelper.floor_double(box.maxY);
        int minZ = MathHelper.floor_double(box.minZ - .15), maxZ = MathHelper.floor_double(box.maxZ + .15);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = minY; y <= maxY; y++)
            for (int z = minZ; z <= maxZ; z++)
                for (int x = minX; x <= maxX; x++) {
                    if (level.getBlockState(pos.set(x, y, z)).getBlock() == Blocks.snow_layer) return true;
                }
        return false;
    }
}
