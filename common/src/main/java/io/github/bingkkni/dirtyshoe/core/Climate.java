package io.github.bingkkni.dirtyshoe.core;

public final class Climate {
    private double waterAge = 1000, rainBonus, snowBonus, lavaProtection, interval;
    private double activity = 1;
    private boolean wasWater, wasLava, wasRain, wasSnow;
    public double automaticWet, automaticDry, wet, dry;
    public final Manual wetCommand = new Manual(), dryCommand = new Manual();

    public void tick(double seconds, boolean water, boolean lava, boolean dirtyWater, double rain, double dimension) {
        tick(seconds, water, lava, dirtyWater, rain, dimension, true, 0);
    }
    public void tick(double seconds, boolean water, boolean lava, boolean dirtyWater, double rain, double dimension, boolean moving) {
        tick(seconds, water, lava, dirtyWater, rain, dimension, moving, 0);
    }
    public void tick(double seconds, boolean water, boolean lava, boolean dirtyWater, double rain, double dimension, boolean moving, double snow) {
        activity = moving ? 1 : .3;
        wetCommand.tick(seconds); dryCommand.tick(seconds);
        if (wasWater && !water) waterAge = 0; else waterAge += seconds * activity;
        if (snow > 0 && snowBonus < snow) snowBonus = snow;
        // One shared five-tick clock survives environment transitions.
        interval += seconds;
        while (interval + 1e-9 >= .25) {
            interval = Math.max(0, interval - .25);
            if (rain > 0) {
                boolean thunder = rain >= 1;
                double cap = thunder ? 1.25 : 1;
                rainBonus = rainBonus > cap
                    ? Math.max(cap, rainBonus - .015 * activity)
                    : Math.min(cap, rainBonus + (thunder ? .04 : .03) * activity);
            } else rainBonus = Math.max(0, rainBonus - .015 * activity);
            if (snow > 0) {
                snowBonus = snowBonus > snow
                    ? Math.max(snow, snowBonus - .025 * activity)
                    : snow;
            } else snowBonus = Math.max(0, snowBonus - .025 * activity);
            lavaProtection = lava ? Math.min(1, lavaProtection + .15 * activity)
                : Math.max(0, lavaProtection - (water ? .125 : .03) * activity);
        }
        automaticWet = Math.max(Math.max(dirtyWater ? .5 : 0, snowBonus), Math.max(rainBonus, decay(waterAge, .75)));
        automaticDry = 1 - dimension * (1 - lavaProtection);
        refresh();
        wasWater = water; wasLava = lava; wasRain = rain > 0; wasSnow = snow > 0;
    }
    public double ordinaryMultiplier() { return ordinaryMultiplier(1); }
    public double ordinaryMultiplier(double ground) {
        return (wet > 0 ? 1 + wet * ground * (1 + wet) : ground) * (1 - dry);
    }
    // Biome staining is not driven by rain; only manual humidity, dimension and dryness modify it.
    public double stainMultiplier() { return (1 + wetCommand.level * .25) * (1 - dry); }
    public boolean moist(boolean water, double rain) { return water || rain > 0 || wet > 0; }
    public static int level(double change) { return Math.min(255, Math.max(0, (int) Math.ceil(change * 4 - 1e-9))); }
    public static double decay(double age, double initial) {
        if (initial <= 0 || age >= 60) return 0;
        if (age < 3) return initial + (.5 - initial) * Math.max(0, age) / 3;
        if (age < 15) return .5 - .2 * (age - 3) / 12;
        return .3 * (60 - age) / 45;
    }
    public double remaining(boolean wetEffect) {
        Manual m = wetEffect ? wetCommand : dryCommand;
        double system = wetEffect ? automaticWet : automaticDry;
        if (m.level > 0 && m.level * .25 >= system - 1e-8) return m.remaining;
        if (wetEffect) {
            if (wasRain || wasSnow || (wasWater && automaticWet >= .5)) return -1;
            return Math.max(Math.max(0, 60 - waterAge) / activity,
                Math.max(recoveryTime(rainBonus, .015), recoveryTime(snowBonus, .025)));
        }
        if (wasLava || automaticDry > lavaProtection + .0001) return -1;
        return recoveryTime(lavaProtection, wasWater ? .125 : .03);
    }
    private double recoveryTime(double value, double step) {
        return value <= 0 ? 0 : Math.max(0, Math.ceil(value / (step * activity) - 1e-9) * .25 - interval);
    }
    public void refresh() {
        wet = Math.max(automaticWet, wetCommand.level * .25);
        dry = Math.max(automaticDry, Math.min(1, dryCommand.level * .25));
    }
    public Snapshot snapshot() {
        return new Snapshot(waterAge, rainBonus, snowBonus, lavaProtection, interval, activity,
            wasWater, wasLava, wasRain, wasSnow, automaticWet, automaticDry, wet, dry,
            wetCommand.level, wetCommand.remaining, dryCommand.level, dryCommand.remaining);
    }
    public void restore(Snapshot s) {
        waterAge = s.waterAge; rainBonus = s.rainBonus; snowBonus = s.snowBonus;
        lavaProtection = s.lavaProtection; interval = s.interval; activity = s.activity;
        wasWater = s.wasWater; wasLava = s.wasLava; wasRain = s.wasRain; wasSnow = s.wasSnow;
        automaticWet = s.automaticWet; automaticDry = s.automaticDry; wet = s.wet; dry = s.dry;
        wetCommand.level = s.wetManualLevel; wetCommand.remaining = s.wetManualRemaining;
        dryCommand.level = s.dryManualLevel; dryCommand.remaining = s.dryManualRemaining;
    }
    public void clear() { restore(new Climate().snapshot()); }
    public static final class Snapshot {
        public final double waterAge, rainBonus, snowBonus, lavaProtection, interval, activity;
        public final boolean wasWater, wasLava, wasRain, wasSnow;
        public final double automaticWet, automaticDry, wet, dry;
        public final int wetManualLevel, dryManualLevel;
        public final double wetManualRemaining, dryManualRemaining;
        public Snapshot(double waterAge, double rainBonus, double snowBonus, double lavaProtection,
                        double interval, double activity, boolean wasWater, boolean wasLava,
                        boolean wasRain, boolean wasSnow, double automaticWet, double automaticDry,
                        double wet, double dry, int wetManualLevel, double wetManualRemaining,
                        int dryManualLevel, double dryManualRemaining) {
            this.waterAge = waterAge; this.rainBonus = rainBonus; this.snowBonus = snowBonus;
            this.lavaProtection = lavaProtection; this.interval = interval; this.activity = activity;
            this.wasWater = wasWater; this.wasLava = wasLava; this.wasRain = wasRain; this.wasSnow = wasSnow;
            this.automaticWet = automaticWet; this.automaticDry = automaticDry; this.wet = wet; this.dry = dry;
            this.wetManualLevel = wetManualLevel; this.wetManualRemaining = wetManualRemaining;
            this.dryManualLevel = dryManualLevel; this.dryManualRemaining = dryManualRemaining;
        }
    }
    public static final class Manual {
        public int level;
        public double remaining;
        public void set(int level, double duration) { this.level = level; remaining = level == 0 ? 0 : duration; }
        public void tick(double dt) {
            if (level != 0 && remaining >= 0) { remaining -= dt; if (remaining <= 0) { level = 0; remaining = 0; } }
        }
    }
}
