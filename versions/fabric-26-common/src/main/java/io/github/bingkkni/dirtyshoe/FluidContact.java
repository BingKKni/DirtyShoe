package io.github.bingkkni.dirtyshoe;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.core.LegPixel;
import io.github.bingkkni.dirtyshoe.mixin.AvatarRendererAccess;
import net.minecraft.client.Minecraft;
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
    public final boolean[] water = new boolean[LegPixel.COUNT], lava = new boolean[LegPixel.COUNT], dirty = new boolean[LegPixel.COUNT];
    public final boolean[] snow = new boolean[LegPixel.COUNT], powderSnow = new boolean[LegPixel.COUNT];
    public int waterColor = 0x617b64;
    public boolean hasWater, hasLava, hasDirty, hasSnow, hasPowderSnow;
    private static final TagKey<Biome> SWAMPS = TagKey.create(Registries.BIOME, Identifier.parse("c:is_swamp"));
    private static final TagKey<Biome> DIRTY = TagKey.create(Registries.BIOME, Identifier.parse("dirtyshoe:dirty_water"));

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static FluidContact sample(Minecraft mc, GroundRules rules, boolean moving) {
        FluidContact result = new FluidContact();
        var p = mc.player;
        if (p == null || mc.level == null) return result;
        boolean checkFluid = p.isInWater() || p.isInLava();
        boolean checkSnow = !p.isSpectator() && (p.isInPowderSnow || hasSnowNearby(mc.level, p.getBoundingBox()));
        if (!checkFluid && !checkSnow) return result;
        var renderer = mc.getEntityRenderDispatcher().getRenderer(p);
        if (!(renderer instanceof AvatarRenderer avatar)) return result;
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
        for (int leg = 0; leg < 2; leg++) {
            pose.pushPose();
            (leg == 0 ? model.rightLeg : model.leftLeg).translateAndRotate(pose);
            for (int i = leg * LegPixel.PER_LEG; i < (leg + 1) * LegPixel.PER_LEG; i++) {
                LegPixel pixel = LegPixel.ALL.get(i);
                Vector3f v = new Vector3f((float) pixel.x() / 16, (float) (12 - pixel.height()) / 16, (float) pixel.z() / 16);
                pose.last().pose().transformPosition(v);
                double x = p.getX() + v.x, y = p.getY() + v.y, z = p.getZ() + v.z;
                if (checkSnow) {
                    // Clamp to the foot plane so walking swing corners never dip into solid blocks underneath.
                    double sy = Math.max(y, p.getY() + 1e-4);
                    BlockPos snowPos = BlockPos.containing(x, sy, z);
                    BlockState block = mc.level.getBlockState(snowPos);
                    if (block.is(Blocks.POWDER_SNOW)) {
                        result.powderSnow[i] = true; result.hasPowderSnow = true;
                    } else if (block.is(Blocks.SNOW) && sy <= snowPos.getY() + block.getValue(SnowLayerBlock.LAYERS) / 8.0) {
                        result.snow[i] = true; result.hasSnow = true;
                    }
                }
                if (!checkFluid) continue;
                BlockPos pos = BlockPos.containing(x, y, z);
                FluidState fluid = mc.level.getFluidState(pos);
                if (fluid.isEmpty() || y > pos.getY() + fluid.getHeight(mc.level, pos)) {
                    pos = BlockPos.containing(x, y - splash, z);
                    fluid = mc.level.getFluidState(pos);
                    if (fluid.isEmpty()) continue;
                    double top = pos.getY() + fluid.getHeight(mc.level, pos);
                    // Dither the splash edge into a thin, irregular transition rather than a hard line.
                    double edge = splash * (.6 + .4 * ((i * 37 % 101) / 100.0));
                    if (y > top + edge || y < pos.getY()) continue;
                }
                if (fluid.is(FluidTags.LAVA)) { result.lava[i] = true; result.hasLava = true; }
                else if (fluid.is(FluidTags.WATER)) {
                    result.water[i] = true; result.hasWater = true;
                    var biome = mc.level.getBiome(pos);
                    String key = biome.unwrapKey().map(k -> k.identifier().toString()).orElse("");
                    if (rules.dirtyWaterBiomes.contains(key) || biome.is(SWAMPS) || biome.is(DIRTY)) {
                        result.dirty[i] = true; result.hasDirty = true;
                        int c = net.minecraft.client.renderer.BiomeColors.getAverageWaterColor(mc.level, pos);
                        red += c >> 16 & 255; green += c >> 8 & 255; blue += c & 255; colors++;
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
