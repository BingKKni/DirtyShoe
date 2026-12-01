package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.entity.player.EnumPlayerModelParts;
import net.minecraft.util.BlockPos;
import net.minecraft.util.MathHelper;
import net.minecraft.util.Vec3;

public final class DirtyShoeEngine implements AutoCloseable {
    public final SoilState soil = new SoilState(System.nanoTime());
    public final EquipmentTracker equipment = new EquipmentTracker();
    public final DirtyTextures textures = new DirtyTextures();
    public final Climate climate = new Climate();
    public final GroundRules rules;
    public final ClientSession session = new ClientSession(this);
    private Vec3 previous;
    private Integer previousDimension;
    private boolean jumping, jumpDry;
    private double jumpDistance;
    private SoilState.WashSession wash, snowWash;
    private int washKind;
    private int tick;
    public double ground = 1, dimension = 1, rain, currentMultiplier = 1;
    public boolean inWater, inLava;
    public FluidContact contact = new FluidContact();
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
        EntityPlayerSP p = mc.thePlayer;
        if (p == null || mc.theWorld == null || mc.isGamePaused()) return;
        if (refreshTextures) { textures.close(); refreshTextures = false; }
        if (!session.beforeTick()) return;
        textures.prepare(soil, equipment);
        soil.leftOuter = p.isWearing(EnumPlayerModelParts.LEFT_PANTS_LEG);
        soil.rightOuter = p.isWearing(EnumPlayerModelParts.RIGHT_PANTS_LEG);
        Vec3 now = new Vec3(p.posX, p.posY, p.posZ);
        if (previousDimension == null || previousDimension.intValue() != p.dimension) { previousDimension = p.dimension; teleport(); }
        Vec3 delta = previous == null ? new Vec3(0, 0, 0) : now.subtract(previous);
        previous = now;
        double lenSq = delta.xCoord * delta.xCoord + delta.yCoord * delta.yCoord + delta.zCoord * delta.zCoord;
        if (lenSq > 16) { delta = new Vec3(0, 0, 0); lenSq = 0; jumping = false; jumpDistance = 0; }
        double horizontal = Math.hypot(delta.xCoord, delta.zCoord), distance = Math.sqrt(lenSq);
        boolean moving = distance > .0001;
        contact = FluidContact.sample(mc, rules, moving);
        inWater = contact.hasWater; inLava = contact.hasLava;
        BlockPos headPos = new BlockPos(MathHelper.floor_double(p.posX), MathHelper.floor_double(p.getEntityBoundingBox().maxY), MathHelper.floor_double(p.posZ));
        boolean exposed = mc.theWorld.isRainingAt(headPos);
        rain = exposed ? (mc.theWorld.isThundering() ? 1 : .75) : 0;
        dimension = p.dimension == 1 ? .4 : p.dimension == -1 ? .35 : 1;
        double snowWet = contact.hasSnow ? .5 : 0;
        climate.tick(.05, inWater, inLava, contact.hasDirty, rain, dimension, moving, snowWet);
        BlockPos onPos = new BlockPos(MathHelper.floor_double(p.posX), MathHelper.floor_double(p.posY - 0.2), MathHelper.floor_double(p.posZ));
        ground = rules.factor(mc.theWorld.getBlockState(onPos));
        boolean canMove = !p.isRiding() && !p.capabilities.isFlying && !p.isSpectator() && !p.isPlayerSleeping();
        double locomotion = p.isSprinting() ? 1.05 : 1;
        double cleanFactor = inWater && !contact.hasDirty ? .5 : 1;
        double multiplier = climate.ordinaryMultiplier(ground) * cleanFactor * locomotion;
        currentMultiplier = multiplier * soil.meanColor(i -> true);
        if (canMove) {
            if (jumping) {
                jumpDistance += horizontal;
                jumpDry &= !climate.moist(inWater, rain);
                if (p.onGround) {
                    soil.walk(jumpDistance, multiplier * (jumpDry ? .95 : 1));
                    if (jumpDry) soil.shake();
                    jumping = false; jumpDistance = 0;
                } else if (inWater) { jumping = false; jumpDistance = 0; }
            } else if (p.onGround) soil.walk(horizontal, multiplier);
        } else { jumping = false; jumpDistance = 0; }
        if (contact.hasLava) {
            beginWash(2);
            wash.observe(soil.layers(), contact.lava);
            if (!p.isSpectator()) wash.wash(soil.layers(), contact.lava, distance, .30);
        } else if (contact.hasWater) {
            boolean[] clean = new boolean[LegPixel.COUNT]; boolean any = false;
            for (int i = 0; i < clean.length; i++) { clean[i] = contact.water[i] && !contact.dirty[i]; any |= clean[i]; }
            if (any) {
                beginWash(1); wash.observe(soil.layers(), clean);
                if (!p.isSpectator() && horizontal > .0001) wash.wash(soil.layers(), clean, horizontal, .05);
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
                soil.stain(contact.dirty, .004 * horizontal / .5 * modifier, .8, contact.waterColor);
            }
        }
        if (++tick % 2 == 0) textures.prepare(soil, equipment);
        session.afterTick();
    }

    private void beginWash(int kind) {
        if (wash == null || kind != washKind) { wash = new SoilState.WashSession(); washKind = kind; }
    }

    @Override public void close() { session.close(); textures.close(); }
}
