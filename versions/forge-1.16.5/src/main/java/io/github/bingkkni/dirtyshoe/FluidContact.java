package io.github.bingkkni.dirtyshoe;

import com.mojang.blaze3d.matrix.MatrixStack;
import io.github.bingkkni.dirtyshoe.core.LegPixel;
import io.github.bingkkni.dirtyshoe.mixin.PlayerRendererAccess;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.SnowBlock;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.player.AbstractClientPlayerEntity;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.PlayerRenderer;
import net.minecraft.client.renderer.entity.model.PlayerModel;
import net.minecraft.fluid.FluidState;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.vector.Vector3d;
import net.minecraft.util.math.vector.Vector4f;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.biome.BiomeColors;

public final class FluidContact {
    public final boolean[] water = new boolean[LegPixel.COUNT], lava = new boolean[LegPixel.COUNT], dirty = new boolean[LegPixel.COUNT];
    public final boolean[] snow = new boolean[LegPixel.COUNT];
    public int waterColor = 0x617b64;
    public boolean hasWater, hasLava, hasDirty, hasSnow;

    public static FluidContact sample(Minecraft mc, GroundRules rules, boolean moving) {
        FluidContact result = new FluidContact();
        AbstractClientPlayerEntity p = mc.player;
        if (p == null || mc.level == null) return result;
        boolean checkFluid = p.isInWater() || p.isInLava();
        boolean checkSnow = !p.isSpectator() && hasSnowNearby(mc.level, p.getBoundingBox());
        if (!checkFluid && !checkSnow) return result;
        EntityRenderer<?> renderer = mc.getEntityRenderDispatcher().getRenderer(p);
        if (!(renderer instanceof PlayerRenderer)) return result;
        PlayerRenderer playerRenderer = (PlayerRenderer) renderer;
        PlayerModel<AbstractClientPlayerEntity> model = playerRenderer.getModel();
        float bodyRot = p.yBodyRot;
        float headYaw = MathHelper.wrapDegrees(p.yHeadRot - bodyRot);
        float limbPos = p.animationPosition;
        float limbSpeed = Math.min(p.animationSpeed, 1f);
        model.crouching = p.isCrouching();
        model.attackTime = p.getAttackAnim(1f);
        model.riding = p.isPassenger();
        model.young = p.isBaby();
        model.prepareMobModel(p, limbPos, limbSpeed, 1f);
        model.setupAnim(p, limbPos, limbSpeed, p.tickCount, headYaw, p.xRot);
        Vector3d offset = playerRenderer.getRenderOffset(p, 1f);
        MatrixStack pose = new MatrixStack();
        pose.translate(offset.x, offset.y, offset.z);
        ((PlayerRendererAccess) playerRenderer).dirtyshoe$rotations(p, pose, p.tickCount, bodyRot, 1f);
        pose.scale(-1, -1, 1);
        ((PlayerRendererAccess) playerRenderer).dirtyshoe$scale(p, pose, 1f);
        pose.translate(0, -1.501, 0);
        double splash = (moving ? 2 : 1) / 16.0 * .9375;
        long red = 0, green = 0, blue = 0; int colors = 0;
        for (int leg = 0; leg < 2; leg++) {
            pose.pushPose();
            (leg == 0 ? model.rightLeg : model.leftLeg).translateAndRotate(pose);
            for (int i = leg * LegPixel.PER_LEG; i < (leg + 1) * LegPixel.PER_LEG; i++) {
                LegPixel pixel = LegPixel.ALL.get(i);
                Vector4f v = new Vector4f((float) pixel.x() / 16f, (float) (12 - pixel.height()) / 16f, (float) pixel.z() / 16f, 1f);
                v.transform(pose.last().pose());
                double x = p.getX() + v.x(), y = p.getY() + v.y(), z = p.getZ() + v.z();
                if (checkSnow) {
                    double sy = Math.max(y, p.getY() + 1e-4);
                    BlockPos snowPos = new BlockPos(MathHelper.floor(x), MathHelper.floor(sy), MathHelper.floor(z));
                    BlockState block = mc.level.getBlockState(snowPos);
                    if (block.is(Blocks.SNOW) && sy <= snowPos.getY() + block.getValue(SnowBlock.LAYERS) / 8.0) {
                        result.snow[i] = true; result.hasSnow = true;
                    }
                }
                if (!checkFluid) continue;
                BlockPos pos = new BlockPos(MathHelper.floor(x), MathHelper.floor(y), MathHelper.floor(z));
                FluidState fluid = mc.level.getFluidState(pos);
                if (fluid.isEmpty() || y > pos.getY() + fluid.getHeight(mc.level, pos)) {
                    pos = new BlockPos(MathHelper.floor(x), MathHelper.floor(y - splash), MathHelper.floor(z));
                    fluid = mc.level.getFluidState(pos);
                    if (fluid.isEmpty()) continue;
                    double top = pos.getY() + fluid.getHeight(mc.level, pos);
                    double edge = splash * (.6 + .4 * ((i * 37 % 101) / 100.0));
                    if (y > top + edge || y < pos.getY()) continue;
                }
                if (fluid.is(FluidTags.LAVA)) { result.lava[i] = true; result.hasLava = true; }
                else if (fluid.is(FluidTags.WATER)) {
                    result.water[i] = true; result.hasWater = true;
                    Biome biome = mc.level.getBiome(pos);
                    ResourceLocation biomeId = biome.getRegistryName();
                    String key = biomeId == null ? "" : biomeId.toString();
                    if (rules.dirtyWaterBiomes.contains(key) || biome.getBiomeCategory() == Biome.Category.SWAMP) {
                        result.dirty[i] = true; result.hasDirty = true;
                        int c = BiomeColors.getAverageWaterColor(mc.level, pos);
                        red += c >> 16 & 255; green += c >> 8 & 255; blue += c & 255; colors++;
                    }
                }
            }
            pose.popPose();
        }
        if (colors > 0) result.waterColor = (int) (red / colors) << 16 | (int) (green / colors) << 8 | (int) (blue / colors);
        return result;
    }

    private static boolean hasSnowNearby(World level, AxisAlignedBB box) {
        int minX = MathHelper.floor(box.minX - .15), maxX = MathHelper.floor(box.maxX + .15);
        int minY = MathHelper.floor(box.minY - .05), maxY = MathHelper.floor(box.maxY);
        int minZ = MathHelper.floor(box.minZ - .15), maxZ = MathHelper.floor(box.maxZ + .15);
        BlockPos.Mutable pos = new BlockPos.Mutable();
        for (int y = minY; y <= maxY; y++)
            for (int z = minZ; z <= maxZ; z++)
                for (int x = minX; x <= maxX; x++) {
                    if (level.getBlockState(pos.set(x, y, z)).is(Blocks.SNOW)) return true;
                }
        return false;
    }
}
