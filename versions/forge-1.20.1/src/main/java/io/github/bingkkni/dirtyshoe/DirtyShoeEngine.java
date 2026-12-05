package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import java.util.Arrays;

public final class DirtyShoeEngine implements AutoCloseable {
    public final SoilState soil = new SoilState(System.nanoTime());
    public final EquipmentTracker equipment = new EquipmentTracker();
    public final DirtyTextures textures = new DirtyTextures();
    public final Climate climate = new Climate();
    public final java.util.Map<java.util.UUID, RemotePlayerState> remoteVisuals = new java.util.HashMap<>();
    public final DirtyShoeSession session = new DirtyShoeSession(this);
    public final GroundRules rules;
    private Vec3 previous;
    private Object previousDimension;
    private boolean jumping, jumpDry;
    private double jumpDistance;
    private SoilState.WashSession wash, snowWash, powderSnowWash;
    private int washKind;
    private final boolean[] cleanWaterScratch = new boolean[LegPixel.COUNT];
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
        wash = null;
        washKind = 0;
        snowWash = null;
        powderSnowWash = null;
    }

    public void teleport() {
        previous = null;
        jumping = false;
        jumpDistance = 0;
        wash = null;
        washKind = 0;
        snowWash = null;
        powderSnowWash = null;
    }

    public void jump() {
        jumping = true;
        jumpDistance = 0;
        jumpDry = !climate.moist(inWater, rain) && !inLava;
    }

    public void tick(Minecraft mc) {
        if (refreshTextures) {
            textures.close();
            refreshTextures = false;
        }
        var p = mc.player;
        if (p == null || mc.level == null || mc.isPaused()) return;
        if (previousDimension != mc.level.dimension()) {
            if (previousDimension != null && !session.serverSynced) equipment.pluginMemory.onDimensionChanged();
            previousDimension = mc.level.dimension();
            teleport();
        }
        equipment.tick(mc);
        if (!session.beforeTick(mc)) {
            session.afterTick(mc);
            return;
        }
        textures.prepare(soil, equipment, false);
        soil.leftOuter = p.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG);
        soil.rightOuter = p.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG);
        Vec3 now = p.position();
        Vec3 delta = previous == null ? Vec3.ZERO : now.subtract(previous);
        previous = now;
        if (delta.lengthSqr() > 16) {
            delta = Vec3.ZERO;
            jumping = false;
            jumpDistance = 0;
        }
        double horizontal = delta.horizontalDistance(), distance = delta.length();
        boolean moving = distance > .0001;
        contact = FluidContact.sample(mc, rules, moving);
        inWater = contact.hasWater;
        inLava = contact.hasLava;
        boolean exposed = mc.level.isRainingAt(BlockPos.containing(p.getX(), p.getBoundingBox().maxY, p.getZ()));
        rain = exposed ? (mc.level.isThundering() ? 1 : .75) : 0;
        dimension = mc.level.dimension().equals(Level.END) ? .4 : mc.level.dimension().equals(Level.NETHER) ? .35 : 1;
        double snowWet = Math.max(contact.hasSnow ? .5 : 0, contact.hasPowderSnow ? .3 : 0);
        climate.tick(.05, inWater, inLava, contact.hasDirty, rain, dimension, moving, snowWet);
        ground = rules.factor(mc.level.getBlockState(p.getOnPos()));
        boolean canMove = !p.isPassenger() && !p.getAbilities().flying && !p.isFallFlying() && !p.isSpectator() && !p.isSleeping();
        double locomotion = p.isSprinting() ? 1.05 : 1;
        double cleanFactor = inWater && !contact.hasDirty ? .5 : 1;
        double multiplier = climate.ordinaryMultiplier(ground) * cleanFactor * locomotion;
        currentMultiplier = multiplier;
        if (canMove) {
            if (jumping) {
                jumpDistance += horizontal;
                jumpDry &= !climate.moist(inWater, rain);
                if (p.onGround()) {
                    soil.walk(jumpDistance, multiplier * (jumpDry ? .95 : 1));
                    if (jumpDry) soil.shake();
                    jumping = false;
                    jumpDistance = 0;
                } else if (inWater) {
                    jumping = false;
                    jumpDistance = 0;
                }
            } else if (p.onGround() && !p.isSwimming()) {
                soil.walk(horizontal, multiplier);
            }
        } else {
            jumping = false;
            jumpDistance = 0;
        }
        if (contact.hasLava) {
            beginWash(2);
            var layers = soil.layers();
            wash.observe(layers, contact.lava);
            if (!p.isSpectator()) wash.wash(layers, contact.lava, distance, .30);
        } else if (contact.hasWater) {
            Arrays.fill(cleanWaterScratch, false);
            boolean any = false;
            for (int i = 0; i < cleanWaterScratch.length; i++) {
                boolean c = contact.water[i] && !contact.dirty[i];
                cleanWaterScratch[i] = c;
                any |= c;
            }
            if (any) {
                beginWash(1);
                var layers = soil.layers();
                wash.observe(layers, cleanWaterScratch);
                if (!p.isSpectator() && horizontal > .0001) {
                    wash.wash(layers, cleanWaterScratch, p.isSwimming() ? distance : horizontal, p.isSwimming() ? .01 : .05);
                }
            } else {
                wash = null;
                washKind = 0;
            }
        } else {
            wash = null;
            washKind = 0;
        }
        if (contact.hasSnow) {
            if (snowWash == null) snowWash = new SoilState.WashSession();
            var layers = soil.layers();
            snowWash.observe(layers, contact.snow);
            if (!p.isSpectator() && distance > .0001) snowWash.wash(layers, contact.snow, distance, .02);
        } else {
            snowWash = null;
        }
        if (contact.hasPowderSnow) {
            if (powderSnowWash == null) powderSnowWash = new SoilState.WashSession();
            var layers = soil.layers();
            powderSnowWash.observe(layers, contact.powderSnow);
            if (!p.isSpectator() && distance > .0001) powderSnowWash.wash(layers, contact.powderSnow, distance, .05);
        } else {
            powderSnowWash = null;
        }
        if (contact.hasDirty && !p.isSpectator()) {
            double modifier = climate.stainMultiplier();
            soil.stain(contact.dirty, .008 * .05 / .5 * modifier, .5, contact.waterColor);
            if (canMove && horizontal > .0001) {
                double walked = p.isSwimming() ? distance : horizontal;
                soil.stain(contact.dirty, (p.isSwimming() ? .006 : .004) * walked / .5 * modifier, .8, contact.waterColor);
            }
        }
        session.afterTick(mc);
    }

    private void beginWash(int kind) {
        if (wash == null || kind != washKind) {
            wash = new SoilState.WashSession();
            washKind = kind;
        }
    }

    @Override
    public void close() {
        session.beforeDisconnect();
        textures.close();
        remoteVisuals.clear();
        equipment.clear();
    }
}
