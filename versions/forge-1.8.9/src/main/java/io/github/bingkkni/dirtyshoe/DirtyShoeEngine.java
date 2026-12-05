package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.entity.player.EnumPlayerModelParts;
import net.minecraft.util.BlockPos;
import net.minecraft.util.MathHelper;

public final class DirtyShoeEngine implements AutoCloseable {
    public final SoilState soil = new SoilState(System.nanoTime());
    public final EquipmentTracker equipment = new EquipmentTracker();
    public final DirtyTextures textures = new DirtyTextures();
    public final Climate climate = new Climate();
    public final GroundRules rules;
    public final ClientSession session = new ClientSession(this);
    private final boolean[] cleanWater = new boolean[LegPixel.COUNT];
    private final BlockPos.MutableBlockPos queryPos = new BlockPos.MutableBlockPos();
    private boolean hasPrevious;
    private double prevX, prevY, prevZ;
    private Integer previousDimension;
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
        hasPrevious = false; jumping = false; jumpDistance = 0;
        wash = null; washKind = 0; snowWash = null;
    }
    public void jump() { jumping = true; jumpDistance = 0; jumpDry = !climate.moist(inWater, rain) && !inLava; }

    public void tick(Minecraft mc) {
        EntityPlayerSP p = mc.thePlayer;
        if (p == null || mc.theWorld == null) return;
        if (refreshTextures) {
            textures.close();
            refreshTextures = false;
            if (mc.isGamePaused()) {
                textures.prepare(soil, equipment, true);
                return;
            }
        }
        if (mc.isGamePaused()) return;
        if (!session.beforeTick()) return;
        textures.prepare(soil, equipment, false);
        soil.leftOuter = p.isWearing(EnumPlayerModelParts.LEFT_PANTS_LEG);
        soil.rightOuter = p.isWearing(EnumPlayerModelParts.RIGHT_PANTS_LEG);
        if (previousDimension == null || previousDimension.intValue() != p.dimension) { previousDimension = p.dimension; teleport(); }
        double dx = 0, dy = 0, dz = 0;
        if (hasPrevious) {
            dx = p.posX - prevX;
            dy = p.posY - prevY;
            dz = p.posZ - prevZ;
        }
        prevX = p.posX; prevY = p.posY; prevZ = p.posZ; hasPrevious = true;
        double lenSq = dx * dx + dy * dy + dz * dz;
        if (lenSq > 16) { dx = 0; dy = 0; dz = 0; lenSq = 0; jumping = false; jumpDistance = 0; }
        double horizontal = Math.hypot(dx, dz), distance = Math.sqrt(lenSq);
        boolean moving = distance > .0001;
        contact = FluidContact.sample(mc, rules, moving);
        inWater = contact.hasWater; inLava = contact.hasLava;
        int blockX = MathHelper.floor_double(p.posX), blockZ = MathHelper.floor_double(p.posZ);
        queryPos.set(blockX, MathHelper.floor_double(p.getEntityBoundingBox().maxY), blockZ);
        boolean exposed = mc.theWorld.isRainingAt(queryPos);
        rain = exposed ? (mc.theWorld.isThundering() ? 1 : .75) : 0;
        dimension = p.dimension == 1 ? .4 : p.dimension == -1 ? .35 : 1;
        double snowWet = contact.hasSnow ? .5 : 0;
        climate.tick(.05, inWater, inLava, contact.hasDirty, rain, dimension, moving, snowWet);
        queryPos.set(blockX, MathHelper.floor_double(p.posY - 0.2), blockZ);
        ground = rules.factor(mc.theWorld.getBlockState(queryPos));
        boolean canMove = !p.isRiding() && !p.capabilities.isFlying && !p.isSpectator() && !p.isPlayerSleeping();
        double locomotion = p.isSprinting() ? 1.05 : 1;
        double cleanFactor = inWater && !contact.hasDirty ? .5 : 1;
        double multiplier = climate.ordinaryMultiplier(ground) * cleanFactor * locomotion;
        currentMultiplier = multiplier;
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
            java.util.List<SoilLayer> layers = soil.layers();
            wash.observe(layers, contact.lava);
            if (!p.isSpectator()) wash.wash(layers, contact.lava, distance, .30);
        } else if (contact.hasWater) {
            boolean any = false;
            for (int i = 0; i < cleanWater.length; i++) { cleanWater[i] = contact.water[i] && !contact.dirty[i]; any |= cleanWater[i]; }
            if (any) {
                beginWash(1);
                java.util.List<SoilLayer> layers = soil.layers();
                wash.observe(layers, cleanWater);
                if (!p.isSpectator() && horizontal > .0001) wash.wash(layers, cleanWater, horizontal, .05);
            } else { wash = null; washKind = 0; }
        } else { wash = null; washKind = 0; }
        if (contact.hasSnow) {
            if (snowWash == null) snowWash = new SoilState.WashSession();
            java.util.List<SoilLayer> layers = soil.layers();
            snowWash.observe(layers, contact.snow);
            if (!p.isSpectator() && distance > .0001) snowWash.wash(layers, contact.snow, distance, .02);
        } else snowWash = null;
        if (contact.hasDirty && !p.isSpectator()) {
            double modifier = climate.stainMultiplier();
            soil.stain(contact.dirty, .008 * .05 / .5 * modifier, .5, contact.waterColor);
            if (canMove && horizontal > .0001) {
                soil.stain(contact.dirty, .004 * horizontal / .5 * modifier, .8, contact.waterColor);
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
