package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.player.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerModelPart;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.vector.Vector3d;
import net.minecraft.world.World;

public final class DirtyShoeEngine implements AutoCloseable {
    public final SoilState soil = new SoilState(System.nanoTime());
    public final EquipmentTracker equipment = new EquipmentTracker();
    public final DirtyTextures textures = new DirtyTextures();
    public final Climate climate = new Climate();
    public final GroundRules rules;
    public final ClientSession session = new ClientSession(this);
    private final BlockPos.Mutable posScratch = new BlockPos.Mutable();
    private final boolean[] cleanScratch = new boolean[LegPixel.COUNT];
    private Vector3d previous;
    private Object previousDimension;
    private boolean jumping, jumpDry;
    private double jumpDistance;
    private SoilState.WashSession wash, snowWash;
    private int washKind;
    private int tick;
    public double ground = 1, dimension = 1, rain, currentMultiplier = 1;
    public boolean inWater, inLava;
    public FluidContact contact = FluidContact.EMPTY;
    public volatile boolean refreshTextures;

    public DirtyShoeEngine(GroundRules rules) {
        this.rules = rules;
        soil.armorCheck = rules.armorCheck;
    }
    public void setArmorCheck(boolean enabled) {
        if (soil.armorCheck == enabled) return;
        soil.armorCheck = enabled;
        wash = null; washKind = 0; snowWash = null;
    }
    public void teleport() {
        previous = null; jumping = false; jumpDistance = 0;
        wash = null; washKind = 0; snowWash = null;
    }
    public void jump() { jumping = true; jumpDistance = 0; jumpDry = !climate.moist(inWater, rain) && !inLava; }

    public void tick(Minecraft mc) {
        ClientPlayerEntity p = mc.player;
        if (p == null || mc.level == null) return;
        if (refreshTextures) { textures.close(); refreshTextures = false; }
        if (mc.isPaused()) return;
        if (!session.beforeTick()) return;
        textures.prepare(soil, equipment, false);
        soil.leftOuter = p.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG);
        soil.rightOuter = p.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG);
        Vector3d now = p.position();
        if (previousDimension != mc.level.dimension()) { previousDimension = mc.level.dimension(); teleport(); }
        Vector3d delta = previous == null ? Vector3d.ZERO : now.subtract(previous);
        previous = now;
        if (delta.lengthSqr() > 16) { delta = Vector3d.ZERO; jumping = false; jumpDistance = 0; }
        double horizontal = Math.hypot(delta.x, delta.z), distance = delta.length();
        boolean moving = distance > .0001;
        contact = FluidContact.sample(mc, rules, moving);
        inWater = contact.hasWater; inLava = contact.hasLava;
        posScratch.set(MathHelper.floor(p.getX()), MathHelper.floor(p.getBoundingBox().maxY), MathHelper.floor(p.getZ()));
        boolean exposed = mc.level.isRainingAt(posScratch);
        rain = exposed ? (mc.level.isThundering() ? 1 : .75) : 0;
        dimension = mc.level.dimension().equals(World.END) ? .4 : mc.level.dimension().equals(World.NETHER) ? .35 : 1;
        double snowWet = contact.hasSnow ? .5 : 0;
        climate.tick(.05, inWater, inLava, contact.hasDirty, rain, dimension, moving, snowWet);
        posScratch.set(MathHelper.floor(p.getX()), MathHelper.floor(p.getY() - 0.2), MathHelper.floor(p.getZ()));
        ground = rules.factor(mc.level.getBlockState(posScratch));
        boolean canMove = !p.isPassenger() && !p.abilities.flying && !p.isFallFlying() && !p.isSpectator() && !p.isSleeping();
        double locomotion = p.isSprinting() ? 1.05 : 1;
        double cleanFactor = inWater && !contact.hasDirty ? .5 : 1;
        double multiplier = climate.ordinaryMultiplier(ground) * cleanFactor * locomotion;
        currentMultiplier = multiplier;
        if (canMove) {
            if (jumping) {
                jumpDistance += horizontal;
                jumpDry &= !climate.moist(inWater, rain);
                if (p.isOnGround()) {
                    soil.walk(jumpDistance, multiplier * (jumpDry ? .95 : 1));
                    if (jumpDry) soil.shake();
                    jumping = false; jumpDistance = 0;
                } else if (inWater) { jumping = false; jumpDistance = 0; }
            } else if (p.isOnGround() && !p.isSwimming()) soil.walk(horizontal, multiplier);
        } else { jumping = false; jumpDistance = 0; }
        if (contact.hasLava) {
            beginWash(2);
            wash.observe(soil.layers(), contact.lava);
            if (!p.isSpectator()) wash.wash(soil.layers(), contact.lava, distance, .30);
        } else if (contact.hasWater) {
            boolean[] clean = cleanScratch; boolean any = false;
            for (int i = 0; i < clean.length; i++) { clean[i] = contact.water[i] && !contact.dirty[i]; any |= clean[i]; }
            if (any) {
                beginWash(1); wash.observe(soil.layers(), clean);
                if (!p.isSpectator() && horizontal > .0001) wash.wash(soil.layers(), clean, p.isSwimming() ? distance : horizontal, p.isSwimming() ? .01 : .05);
            } else { wash = null; washKind = 0; }
        } else { wash = null; washKind = 0; }
        if (contact.hasSnow) {
            if (snowWash == null) snowWash = new SoilState.WashSession();
            snowWash.observe(soil.layers(), contact.snow);
            if (!p.isSpectator() && distance > .0001) snowWash.wash(soil.layers(), contact.snow, distance, .02);
        } else snowWash = null;
        if (contact.hasDirty && !p.isSpectator()) {
            double modifier = climate.stainMultiplier();
            soil.stain(contact.dirty, .008 * .05 / .5 * modifier, .5, contact.waterColor);
            if (canMove && horizontal > .0001) {
                double walked = p.isSwimming() ? distance : horizontal;
                soil.stain(contact.dirty, (p.isSwimming() ? .006 : .004) * walked / .5 * modifier, .8, contact.waterColor);
            }
        }
        if ((++tick & 1) == 0 || !textures.hasLocalSkin()) textures.rebuildLocalSkin(soil);
        session.afterTick();
    }

    private void beginWash(int kind) {
        if (wash == null || kind != washKind) { wash = new SoilState.WashSession(); washKind = kind; }
    }

    @Override public void close() { session.close(); textures.close(); }
}
