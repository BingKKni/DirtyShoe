package io.github.bingkkni.dirtyshoe;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.core.LegPixel;
import io.github.bingkkni.dirtyshoe.mixin.PlayerRendererAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.joml.Vector3f;

public final class FluidContact {
    public static final FluidContact EMPTY = new FluidContact();

    public final boolean[] water = new boolean[LegPixel.COUNT], lava = new boolean[LegPixel.COUNT], dirty = new boolean[LegPixel.COUNT];
    public final boolean[] snow = new boolean[LegPixel.COUNT], powderSnow = new boolean[LegPixel.COUNT];
    public int waterColor = 0x617b64;
    public boolean hasWater, hasLava, hasDirty, hasSnow, hasPowderSnow;

    private static final TagKey<Biome> FORGE_SWAMPS = TagKey.create(Registries.BIOME, new ResourceLocation("forge", "is_swamp"));
    private static final TagKey<Biome> C_SWAMPS = TagKey.create(Registries.BIOME, new ResourceLocation("c", "is_swamp"));
    private static final TagKey<Biome> DIRTY = TagKey.create(Registries.BIOME, new ResourceLocation("dirtyshoe", "dirty_water"));

    public static FluidContact sample(Minecraft mc, GroundRules rules, boolean moving) {
        AbstractClientPlayer p = mc.player;
        if (p == null || mc.level == null) return EMPTY;
        boolean checkFluid = p.isInWater() || p.isInLava();
        boolean checkSnow = !p.isSpectator() && (p.isInPowderSnow || hasSnowNearby(mc.level, p.getBoundingBox()));
        if (!checkFluid && !checkSnow) return EMPTY;
        var renderer = mc.getEntityRenderDispatcher().getRenderer(p);
        if (!(renderer instanceof PlayerRenderer playerRenderer)) return EMPTY;

        FluidContact result = new FluidContact();
        PlayerModel<AbstractClientPlayer> model = playerRenderer.getModel();
        float bodyRot = p.yBodyRot;
        float headYaw = Mth.wrapDegrees(p.yHeadRot - bodyRot);
        float limbPos = p.walkAnimation.position(1f);
        float limbSpeed = Math.min(p.walkAnimation.speed(1f), 1f);
        model.crouching = p.isCrouching();
        model.attackTime = p.getAttackAnim(1f);
        model.riding = p.isPassenger();
        model.young = p.isBaby();
        model.prepareMobModel(p, limbPos, limbSpeed, 1f);
        model.setupAnim(p, limbPos, limbSpeed, p.tickCount, headYaw, p.getXRot());
        var offset = playerRenderer.getRenderOffset(p, 1f);
        PoseStack pose = new PoseStack();
        pose.translate(offset.x, offset.y, offset.z);
        ((PlayerRendererAccess) playerRenderer).dirtyshoe$rotations(p, pose, p.tickCount, bodyRot, 1f);
        pose.scale(-1, -1, 1);
        ((PlayerRendererAccess) playerRenderer).dirtyshoe$scale(p, pose, 1f);
        pose.translate(0, -1.501, 0);

        double splash = (moving ? 2 : 1) / 16.0 * .9375;
        long red = 0, green = 0, blue = 0;
        int colors = 0;
        double pxBase = p.getX(), pyBase = p.getY(), pzBase = p.getZ();

        Vector3f v = new Vector3f();
        BlockPos.MutableBlockPos snowPos = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        boolean hasLastSnow = false;
        long lastSnowKey = 0L;
        BlockState lastSnowBlock = null;

        boolean hasLastFluid = false;
        long lastFluidKey = 0L;
        FluidState lastFluid = null;
        float lastFluidHeight = 0f;

        boolean hasLastBiome = false;
        long lastBiomeKey = 0L;
        boolean lastDirtyBiome = false;
        int lastBiomeWaterColor = 0;

        for (int leg = 0; leg < 2; leg++) {
            pose.pushPose();
            (leg == 0 ? model.rightLeg : model.leftLeg).translateAndRotate(pose);
            Matrix4f matrix = pose.last().pose();
            for (int i = leg * LegPixel.PER_LEG; i < (leg + 1) * LegPixel.PER_LEG; i++) {
                LegPixel pixel = LegPixel.ALL.get(i);
                v.set((float) pixel.x() / 16f, (float) (12 - pixel.height()) / 16f, (float) pixel.z() / 16f);
                matrix.transformPosition(v);
                double x = pxBase + v.x, y = pyBase + v.y, z = pzBase + v.z;

                if (checkSnow) {
                    double sy = Math.max(y, pyBase + 1e-4);
                    int sbx = Mth.floor(x), sby = Mth.floor(sy), sbz = Mth.floor(z);
                    snowPos.set(sbx, sby, sbz);
                    long sKey = snowPos.asLong();
                    BlockState block;
                    if (hasLastSnow && sKey == lastSnowKey) {
                        block = lastSnowBlock;
                    } else {
                        block = mc.level.getBlockState(snowPos);
                        hasLastSnow = true;
                        lastSnowKey = sKey;
                        lastSnowBlock = block;
                    }
                    if (block.is(Blocks.POWDER_SNOW)) {
                        result.powderSnow[i] = true;
                        result.hasPowderSnow = true;
                    } else if (block.is(Blocks.SNOW) && sy <= sby + block.getValue(SnowLayerBlock.LAYERS) / 8.0) {
                        result.snow[i] = true;
                        result.hasSnow = true;
                    }
                }

                if (!checkFluid) continue;
                int bx = Mth.floor(x), by = Mth.floor(y), bz = Mth.floor(z);
                pos.set(bx, by, bz);
                long fKey = pos.asLong();
                FluidState fluid;
                float fHeight;
                if (hasLastFluid && fKey == lastFluidKey) {
                    fluid = lastFluid;
                    fHeight = lastFluidHeight;
                } else {
                    fluid = mc.level.getFluidState(pos);
                    fHeight = fluid.isEmpty() ? 0f : fluid.getHeight(mc.level, pos);
                    hasLastFluid = true;
                    lastFluidKey = fKey;
                    lastFluid = fluid;
                    lastFluidHeight = fHeight;
                }

                if (fluid.isEmpty() || y > by + fHeight) {
                    int sby = Mth.floor(y - splash);
                    if (sby == by) {
                        if (fluid.isEmpty()) continue;
                    } else {
                        by = sby;
                        pos.set(bx, by, bz);
                        fKey = pos.asLong();
                        if (hasLastFluid && fKey == lastFluidKey) {
                            fluid = lastFluid;
                            fHeight = lastFluidHeight;
                        } else {
                            fluid = mc.level.getFluidState(pos);
                            fHeight = fluid.isEmpty() ? 0f : fluid.getHeight(mc.level, pos);
                            hasLastFluid = true;
                            lastFluidKey = fKey;
                            lastFluid = fluid;
                            lastFluidHeight = fHeight;
                        }
                        if (fluid.isEmpty()) continue;
                    }
                    double top = by + fHeight;
                    double edge = splash * (.6 + .4 * ((i * 37 % 101) / 100.0));
                    if (y > top + edge || y < by) continue;
                }

                if (fluid.is(FluidTags.LAVA)) {
                    result.lava[i] = true;
                    result.hasLava = true;
                } else if (fluid.is(FluidTags.WATER)) {
                    result.water[i] = true;
                    result.hasWater = true;
                    boolean isDirty;
                    int avgColor;
                    if (hasLastBiome && fKey == lastBiomeKey) {
                        isDirty = lastDirtyBiome;
                        avgColor = lastBiomeWaterColor;
                    } else {
                        var biome = mc.level.getBiome(pos);
                        String key = biome.unwrapKey().map(k -> k.location().toString()).orElse("");
                        isDirty = rules.dirtyWaterBiomes.contains(key) || biome.is(FORGE_SWAMPS) || biome.is(C_SWAMPS) || biome.is(DIRTY);
                        avgColor = isDirty ? BiomeColors.getAverageWaterColor(mc.level, pos) : 0;
                        hasLastBiome = true;
                        lastBiomeKey = fKey;
                        lastDirtyBiome = isDirty;
                        lastBiomeWaterColor = avgColor;
                    }
                    if (isDirty) {
                        result.dirty[i] = true;
                        result.hasDirty = true;
                        red += (avgColor >> 16) & 255;
                        green += (avgColor >> 8) & 255;
                        blue += avgColor & 255;
                        colors++;
                    }
                }
            }
            pose.popPose();
        }
        if (colors > 0) {
            result.waterColor = ((int) (red / colors) << 16) | ((int) (green / colors) << 8) | (int) (blue / colors);
        }
        return result;
    }

    private static boolean hasSnowNearby(Level level, AABB box) {
        int minX = Mth.floor(box.minX - .15), maxX = Mth.floor(box.maxX + .15);
        int minY = Mth.floor(box.minY - .05), maxY = Mth.floor(box.maxY);
        int minZ = Mth.floor(box.minZ - .15), maxZ = Mth.floor(box.maxZ + .15);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    if (state.is(Blocks.SNOW) || state.is(Blocks.POWDER_SNOW)) return true;
                }
            }
        }
        return false;
    }
}
