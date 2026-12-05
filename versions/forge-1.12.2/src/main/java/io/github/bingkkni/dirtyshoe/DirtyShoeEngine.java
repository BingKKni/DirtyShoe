package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.entity.player.EnumPlayerModelParts;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;

public final class DirtyShoeEngine implements AutoCloseable {
    public final SoilState soil = new SoilState(System.nanoTime());
    public final EquipmentTracker equipment = new EquipmentTracker();
    public final DirtyTextures textures = new DirtyTextures();
    public final Climate climate = new Climate();
    public final GroundRules rules;
    public final ClientSession session = new ClientSession(this);
    private boolean hasPrevious;
    private double prevX, prevY, prevZ;
    private Integer previousDimension;
    private boolean jumping, jumpDry;
    private double jumpDistance;
    private SoilState.WashSession wash, snowWash;
    private int washKind;
    private int tick;
    private final boolean[] cleanScratch = new boolean[LegPixel.COUNT];
    private final BlockPos.MutableBlockPos queryPos = new BlockPos.MutableBlockPos();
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
        hasPrevious = false;
        jumping = false; jumpDistance = 0;
        wash = null; washKind = 0; snowWash = null;
    }

    public void jump() { jumping = true; jumpDistance = 0; jumpDry = !climate.moist(inWater, rain) && !inLava; }

    public void tick(Minecraft mc) {
        textures.drainSwaps();
        EntityPlayerSP p = mc.player;
        if (refreshTextures) {
            textures.close();
            refreshTextures = false;
            if (p != null && mc.world != null && mc.isGamePaused()) {
                textures.prepare(soil, equipment, true);
            }
        }
        if (p == null || mc.world == null || mc.isGamePaused()) return;
        if (!session.beforeTick()) return;
        textures.prepare(soil, equipment, false);
        soil.leftOuter = p.isWearing(EnumPlayerModelParts.LEFT_PANTS_LEG);
        soil.rightOuter = p.isWearing(EnumPlayerModelParts.RIGHT_PANTS_LEG);
        if (previousDimension == null || previousDimension.intValue() != p.dimension) {
            previousDimension = Integer.valueOf(p.dimension);
            teleport();
        }
        double dx = 0, dy = 0, dz = 0;
        if (hasPrevious) {
            dx = p.posX - prevX;
            dy = p.posY - prevY;
            dz = p.posZ - prevZ;
        }
        hasPrevious = true;
        prevX = p.posX; prevY = p.posY; prevZ = p.posZ;
        double distSq = dx * dx + dy * dy + dz * dz;
        if (distSq > 16) {
            dx = dy = dz = 0;
            distSq = 0;
            jumping = false; jumpDistance = 0;
        }
        double horizontal = Math.hypot(dx, dz), distance = Math.sqrt(distSq);
        boolean moving = distance > .0001;
        boolean spectator = p.isSpectator();
        contact = FluidContact.sample(mc, rules, moving);
        inWater = contact.hasWater; inLava = contact.hasLava;
        queryPos.setPos(MathHelper.floor(p.posX), MathHelper.floor(p.getEntityBoundingBox().maxY), MathHelper.floor(p.posZ));
        boolean exposed = mc.world.isRainingAt(queryPos);
        rain = exposed ? (mc.world.isThundering() ? 1 : .75) : 0;
        dimension = p.dimension == 1 ? .4 : p.dimension == -1 ? .35 : 1;
        double snowWet = contact.hasSnow ? .5 : 0;
        if (!spectator) {
            climate.tick(.05, inWater, inLava, contact.hasDirty, rain, dimension, moving, snowWet);
        }
        queryPos.setPos(MathHelper.floor(p.posX), MathHelper.floor(p.posY - 0.2), MathHelper.floor(p.posZ));
        ground = rules.factor(mc.world.getBlockState(queryPos));
        boolean canMove = !p.isRiding() && !p.capabilities.isFlying && !p.isElytraFlying() && !spectator && !p.isPlayerSleeping();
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
        if (!spectator) {
            if (contact.hasLava) {
                beginWash(2);
                wash.observe(soil.layers(), contact.lava);
                wash.wash(soil.layers(), contact.lava, distance, .30);
            } else if (contact.hasWater) {
                boolean[] clean = cleanScratch;
                boolean any = false;
                for (int i = 0; i < clean.length; i++) {
                    clean[i] = contact.water[i] && !contact.dirty[i];
                    any |= clean[i];
                }
                if (any) {
                    beginWash(1);
                    wash.observe(soil.layers(), clean);
                    if (horizontal > .0001) wash.wash(soil.layers(), clean, horizontal, .05);
                } else { wash = null; washKind = 0; }
            } else { wash = null; washKind = 0; }
            if (contact.hasSnow) {
                if (snowWash == null) snowWash = new SoilState.WashSession();
                snowWash.observe(soil.layers(), contact.snow);
                if (distance > .0001) snowWash.wash(soil.layers(), contact.snow, distance, .02);
            } else snowWash = null;
            if (contact.hasDirty) {
                double modifier = climate.stainMultiplier();
                soil.stain(contact.dirty, .008 * .05 / .5 * modifier, .5, contact.waterColor);
                if (canMove && horizontal > .0001) {
                    soil.stain(contact.dirty, .004 * horizontal / .5 * modifier, .8, contact.waterColor);
                }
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
