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
import net.minecraft.util.math.vector.Matrix4f;
import net.minecraft.util.math.vector.Vector3d;
import net.minecraft.util.math.vector.Vector4f;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.biome.BiomeColors;

public final class FluidContact {
    public static final FluidContact EMPTY = new FluidContact();
    private static final Vector4f VEC_SCRATCH = new Vector4f();
    private static final BlockPos.Mutable POS_SCRATCH = new BlockPos.Mutable();

    private static final byte KIND_NONE = 0, KIND_LAVA = 1, KIND_WATER = 2, KIND_DIRTY_WATER = 3;

    private static final class FluidCell {
        int x = Integer.MIN_VALUE, y = Integer.MIN_VALUE, z = Integer.MIN_VALUE;
        boolean valid;
        byte kind;
        float height;
        int waterColor;

        void reset() { valid = false; }

        void query(World level, GroundRules rules, BlockPos.Mutable pos, int bx, int by, int bz) {
            if (valid && x == bx && y == by && z == bz) return;
            x = bx; y = by; z = bz; valid = true;
            pos.set(bx, by, bz);
            FluidState fluid = level.getFluidState(pos);
            if (fluid.isEmpty()) {
                kind = KIND_NONE;
                height = 0f;
                return;
            }
            height = fluid.getHeight(level, pos);
            if (fluid.is(FluidTags.LAVA)) {
                kind = KIND_LAVA;
            } else if (fluid.is(FluidTags.WATER)) {
                Biome biome = level.getBiome(pos);
                ResourceLocation biomeId = biome.getRegistryName();
                String key = biomeId == null ? "" : biomeId.toString();
                if (rules.dirtyWaterBiomes.contains(key) || biome.getBiomeCategory() == Biome.Category.SWAMP) {
                    kind = KIND_DIRTY_WATER;
                    waterColor = BiomeColors.getAverageWaterColor(level, pos);
                } else {
                    kind = KIND_WATER;
                }
            } else {
                kind = KIND_NONE;
            }
        }
    }

    private static final FluidCell PRIMARY_CELL = new FluidCell();
    private static final FluidCell SPLASH_CELL = new FluidCell();

    public final boolean[] water = new boolean[LegPixel.COUNT], lava = new boolean[LegPixel.COUNT], dirty = new boolean[LegPixel.COUNT];
    public final boolean[] snow = new boolean[LegPixel.COUNT];
    public int waterColor = 0x617b64;
    public boolean hasWater, hasLava, hasDirty, hasSnow;

    public static FluidContact sample(Minecraft mc, GroundRules rules, boolean moving) {
        AbstractClientPlayerEntity p = mc.player;
        if (p == null || mc.level == null) return EMPTY;
        boolean checkFluid = p.isInWater() || p.isInLava();
        boolean checkSnow = !p.isSpectator() && hasSnowNearby(mc.level, p.getBoundingBox());
        if (!checkFluid && !checkSnow) return EMPTY;
        EntityRenderer<?> renderer = mc.getEntityRenderDispatcher().getRenderer(p);
        if (!(renderer instanceof PlayerRenderer)) return EMPTY;

        FluidContact result = new FluidContact();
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
        long red = 0, green = 0, blue = 0;
        int colors = 0;
        World level = mc.level;
        BlockPos.Mutable pos = POS_SCRATCH;
        Vector4f v = VEC_SCRATCH;
        PRIMARY_CELL.reset();
        SPLASH_CELL.reset();
        int snowCacheX = Integer.MIN_VALUE, snowCacheY = Integer.MIN_VALUE, snowCacheZ = Integer.MIN_VALUE;
        BlockState snowCachedState = null;

        double px = p.getX(), py = p.getY(), pz = p.getZ();
        for (int leg = 0; leg < 2; leg++) {
            pose.pushPose();
            (leg == 0 ? model.rightLeg : model.leftLeg).translateAndRotate(pose);
            Matrix4f mat = pose.last().pose();
            for (int i = leg * LegPixel.PER_LEG; i < (leg + 1) * LegPixel.PER_LEG; i++) {
                LegPixel pixel = LegPixel.ALL.get(i);
                v.set((float) pixel.x() / 16f, (float) (12 - pixel.height()) / 16f, (float) pixel.z() / 16f, 1f);
                v.transform(mat);
                double x = px + v.x(), y = py + v.y(), z = pz + v.z();
                int bx = MathHelper.floor(x), bz = MathHelper.floor(z);
                if (checkSnow) {
                    double sy = Math.max(y, py + 1e-4);
                    int sby = MathHelper.floor(sy);
                    if (snowCachedState == null || bx != snowCacheX || sby != snowCacheY || bz != snowCacheZ) {
                        snowCacheX = bx; snowCacheY = sby; snowCacheZ = bz;
                        snowCachedState = level.getBlockState(pos.set(bx, sby, bz));
                    }
                    if (snowCachedState.is(Blocks.SNOW) && sy <= sby + snowCachedState.getValue(SnowBlock.LAYERS) / 8.0) {
                        result.snow[i] = true;
                        result.hasSnow = true;
                    }
                }
                if (!checkFluid) continue;
                int by = MathHelper.floor(y);
                PRIMARY_CELL.query(level, rules, pos, bx, by, bz);
                FluidCell hit = PRIMARY_CELL;
                if (hit.kind == KIND_NONE || y > by + hit.height) {
                    int splashBy = MathHelper.floor(y - splash);
                    FluidCell fallback;
                    if (splashBy == by) {
                        fallback = PRIMARY_CELL;
                    } else {
                        SPLASH_CELL.query(level, rules, pos, bx, splashBy, bz);
                        fallback = SPLASH_CELL;
                    }
                    if (fallback.kind == KIND_NONE) continue;
                    double top = splashBy + fallback.height;
                    double edge = splash * (.6 + .4 * ((i * 37 % 101) / 100.0));
                    if (y > top + edge || y < splashBy) continue;
                    hit = fallback;
                }
                if (hit.kind == KIND_LAVA) {
                    result.lava[i] = true;
                    result.hasLava = true;
                } else if (hit.kind == KIND_WATER) {
                    result.water[i] = true;
                    result.hasWater = true;
                } else if (hit.kind == KIND_DIRTY_WATER) {
                    result.water[i] = true;
                    result.hasWater = true;
                    result.dirty[i] = true;
                    result.hasDirty = true;
                    int c = hit.waterColor;
                    red += (c >> 16) & 255;
                    green += (c >> 8) & 255;
                    blue += c & 255;
                    colors++;
                }
            }
            pose.popPose();
        }
        if (colors > 0) {
            result.waterColor = (int) (red / colors) << 16 | (int) (green / colors) << 8 | (int) (blue / colors);
        }
        return result;
    }

    private static boolean hasSnowNearby(World level, AxisAlignedBB box) {
        int minX = MathHelper.floor(box.minX - .15), maxX = MathHelper.floor(box.maxX + .15);
        int minY = MathHelper.floor(box.minY - .05), maxY = MathHelper.floor(box.maxY);
        int minZ = MathHelper.floor(box.minZ - .15), maxZ = MathHelper.floor(box.maxZ + .15);
        BlockPos.Mutable pos = POS_SCRATCH;
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    if (level.getBlockState(pos.set(x, y, z)).is(Blocks.SNOW)) return true;
                }
            }
        }
        return false;
    }
}
