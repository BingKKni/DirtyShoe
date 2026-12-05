package io.github.bingkkni.dirtyshoe;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.core.LegPixel;
import io.github.bingkkni.dirtyshoe.mixin.AvatarRendererAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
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
import org.joml.Vector3f;

public final class FluidContact {
    public static final FluidContact EMPTY = new FluidContact();
    public final boolean[] water = new boolean[LegPixel.COUNT], lava = new boolean[LegPixel.COUNT], dirty = new boolean[LegPixel.COUNT];
    public final boolean[] snow = new boolean[LegPixel.COUNT], powderSnow = new boolean[LegPixel.COUNT];
    public int waterColor = 0x617b64;
    public boolean hasWater, hasLava, hasDirty, hasSnow, hasPowderSnow;
    private static final TagKey<Biome> SWAMPS = TagKey.create(Registries.BIOME, Identifier.parse("c:is_swamp"));
    private static final TagKey<Biome> DIRTY = TagKey.create(Registries.BIOME, Identifier.parse("dirtyshoe:dirty_water"));

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static FluidContact sample(Minecraft mc, GroundRules rules, boolean moving) {
        var p = mc.player;
        if (p == null || mc.level == null) return EMPTY;
        boolean checkFluid = p.isInWater() || p.isInLava();
        boolean checkSnow = !p.isSpectator() && (p.isInPowderSnow || hasSnowNearby(mc.level, p.getBoundingBox()));
        if (!checkFluid && !checkSnow) return EMPTY;
        var renderer = mc.getEntityRenderDispatcher().getRenderer(p);
        if (!(renderer instanceof AvatarRenderer avatar)) return EMPTY;
        FluidContact result = new FluidContact();
        AvatarRenderState state = (AvatarRenderState) avatar.createRenderState();
        avatar.extractRenderState(p, state, 1);
        var model = (net.minecraft.client.model.player.PlayerModel) avatar.getModel(); model.setupAnim(state);
        var offset = avatar.getRenderOffset(state);
        PoseStack pose = new PoseStack();
        pose.translate(offset.x, offset.y, offset.z);
        pose.scale(state.scale, state.scale, state.scale);
        ((AvatarRendererAccess) avatar).dirtyshoe$rotations(state, pose, state.bodyRot, state.scale);
        pose.scale(-1, -1, 1);
        ((AvatarRendererAccess) avatar).dirtyshoe$scale(state, pose);
        pose.translate(0, -1.501, 0);
        model.root().translateAndRotate(pose);
        double splash = (moving ? 2 : 1) / 16.0 * .9375 * state.scale;
        long red = 0, green = 0, blue = 0; int colors = 0;
        Vector3f v = new Vector3f();
        BlockPos.MutableBlockPos snowPos = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        boolean hasLastSnow = false;
        int lastSnowX = 0, lastSnowY = 0, lastSnowZ = 0;
        BlockState lastSnowBlock = null;
        boolean hasLastFluid = false;
        int lastFluidX = 0, lastFluidY = 0, lastFluidZ = 0;
        FluidState lastFluid = null;
        double lastFluidHeight = 0;
        boolean hasLastWater = false;
        int lastWaterX = 0, lastWaterY = 0, lastWaterZ = 0;
        boolean lastWaterDirty = false;
        int lastWaterColor = 0;
        double px = p.getX(), py = p.getY(), pz = p.getZ();
        for (int leg = 0; leg < 2; leg++) {
            pose.pushPose();
            (leg == 0 ? model.rightLeg : model.leftLeg).translateAndRotate(pose);
            var matrix = pose.last().pose();
            for (int i = leg * LegPixel.PER_LEG; i < (leg + 1) * LegPixel.PER_LEG; i++) {
                LegPixel pixel = LegPixel.ALL.get(i);
                v.set((float) pixel.x() / 16f, (float) (12 - pixel.height()) / 16f, (float) pixel.z() / 16f);
                matrix.transformPosition(v);
                double x = px + v.x, y = py + v.y, z = pz + v.z;
                if (checkSnow) {
                    // Clamp to the foot plane so walking swing corners never dip into solid blocks underneath.
                    double sy = Math.max(y, py + 1e-4);
                    int sbx = Mth.floor(x), sby = Mth.floor(sy), sbz = Mth.floor(z);
                    if (!hasLastSnow || sbx != lastSnowX || sby != lastSnowY || sbz != lastSnowZ) {
                        snowPos.set(sbx, sby, sbz);
                        lastSnowBlock = mc.level.getBlockState(snowPos);
                        lastSnowX = sbx; lastSnowY = sby; lastSnowZ = sbz; hasLastSnow = true;
                    }
                    if (lastSnowBlock.is(Blocks.POWDER_SNOW)) {
                        result.powderSnow[i] = true; result.hasPowderSnow = true;
                    } else if (lastSnowBlock.is(Blocks.SNOW) && sy <= sby + lastSnowBlock.getValue(SnowLayerBlock.LAYERS) / 8.0) {
                        result.snow[i] = true; result.hasSnow = true;
                    }
                }
                if (!checkFluid) continue;
                int fx = Mth.floor(x), fy = Mth.floor(y), fz = Mth.floor(z);
                if (!hasLastFluid || fx != lastFluidX || fy != lastFluidY || fz != lastFluidZ) {
                    pos.set(fx, fy, fz);
                    lastFluid = mc.level.getFluidState(pos);
                    lastFluidHeight = lastFluid.isEmpty() ? 0 : lastFluid.getHeight(mc.level, pos);
                    lastFluidX = fx; lastFluidY = fy; lastFluidZ = fz; hasLastFluid = true;
                }
                FluidState fluid = lastFluid;
                if (fluid.isEmpty() || y > fy + lastFluidHeight) {
                    int sfy = Mth.floor(y - splash);
                    if (sfy != lastFluidY || fx != lastFluidX || fz != lastFluidZ) {
                        pos.set(fx, sfy, fz);
                        lastFluid = mc.level.getFluidState(pos);
                        lastFluidHeight = lastFluid.isEmpty() ? 0 : lastFluid.getHeight(mc.level, pos);
                        lastFluidX = fx; lastFluidY = sfy; lastFluidZ = fz;
                    }
                    fluid = lastFluid;
                    if (fluid.isEmpty()) continue;
                    double top = sfy + lastFluidHeight;
                    // Dither the splash edge into a thin, irregular transition rather than a hard line.
                    double edge = splash * (.6 + .4 * ((i * 37 % 101) / 100.0));
                    if (y > top + edge || y < sfy) continue;
                    fy = sfy;
                }
                if (fluid.is(FluidTags.LAVA)) { result.lava[i] = true; result.hasLava = true; }
                else if (fluid.is(FluidTags.WATER)) {
                    result.water[i] = true; result.hasWater = true;
                    if (!hasLastWater || fx != lastWaterX || fy != lastWaterY || fz != lastWaterZ) {
                        pos.set(fx, fy, fz);
                        var biome = mc.level.getBiome(pos);
                        boolean isDirty = biome.is(SWAMPS) || biome.is(DIRTY)
                            || (!rules.dirtyWaterBiomes.isEmpty() && biome.unwrapKey().map(k -> rules.dirtyWaterBiomes.contains(k.identifier().toString())).orElse(false));
                        lastWaterDirty = isDirty;
                        if (isDirty) lastWaterColor = BiomeColors.getAverageWaterColor(mc.level, pos);
                        lastWaterX = fx; lastWaterY = fy; lastWaterZ = fz; hasLastWater = true;
                    }
                    if (lastWaterDirty) {
                        result.dirty[i] = true; result.hasDirty = true;
                        red += lastWaterColor >> 16 & 255; green += lastWaterColor >> 8 & 255; blue += lastWaterColor & 255; colors++;
                    }
                }
            }
            pose.popPose();
        }
        if (colors > 0) result.waterColor = (int) (red / colors) << 16 | (int) (green / colors) << 8 | (int) (blue / colors);
        return result;
    }
    private static boolean hasSnowNearby(Level level, AABB box) {
        int minX = Mth.floor(box.minX - .15), maxX = Mth.floor(box.maxX + .15);
        int minY = Mth.floor(box.minY - .05), maxY = Mth.floor(box.maxY);
        int minZ = Mth.floor(box.minZ - .15), maxZ = Mth.floor(box.maxZ + .15);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = minY; y <= maxY; y++)
            for (int z = minZ; z <= maxZ; z++)
                for (int x = minX; x <= maxX; x++) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    if (state.is(Blocks.SNOW) || state.is(Blocks.POWDER_SNOW)) return true;
                }
        return false;
    }
}
