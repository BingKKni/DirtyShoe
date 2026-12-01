package io.github.bingkkni.dirtyshoe.core;

import java.util.*;
import java.util.function.IntPredicate;

public final class SoilState {
    public final SoilLayer inner = new SoilLayer(), outer = new SoilLayer();
    public SoilLayer boots, leggings;
    public boolean armorCheck = true;
    public boolean leftOuter = true, rightOuter = true;
    private final Random random;
    private double dustBudget;
    private final double[] stainBudgets = new double[2];
    private long contacts;
    public SoilState(long seed) { random = new Random(seed); Arrays.fill(outer.original, 0); }
    public long contacts() { return contacts; }
    public double dustBudget() { return dustBudget; }
    public double stainBudget(int channel) { return stainBudgets[channel]; }
    public void restoreScalars(boolean armorCheck, long contacts, double dustBudget, double stain0, double stain1) {
        this.armorCheck = armorCheck; this.contacts = contacts; this.dustBudget = dustBudget;
        stainBudgets[0] = stain0; stainBudgets[1] = stain1;
    }
    public void clearSkinOnly() {
        inner.clear(); outer.clear(); contacts = 0; dustBudget = 0; Arrays.fill(stainBudgets, 0);
    }
    public List<SoilLayer> layers() {
        List<SoilLayer> result = new ArrayList<>();
        if (armorCheck && boots != null) result.add(boots);
        if (armorCheck && leggings != null) result.add(leggings);
        result.add(outer); result.add(inner); return result;
    }
    public boolean outerVisible(int i) { return outer.exists(i) && (LegPixel.ALL.get(i).leg() == 0 ? rightOuter : leftOuter); }
    public SoilLayer exposed(int i) {
        if (armorCheck && boots != null && boots.exists(i)) return boots;
        if (armorCheck && leggings != null && leggings.exists(i)) return leggings;
        return outerVisible(i) ? outer : inner;
    }
    public SoilLayer target(int i) {
        if (armorCheck && boots != null && boots.exists(i) && boots.depth[i] < .6999) return boots;
        if (armorCheck && leggings != null && leggings.exists(i) && leggings.depth[i] < .6999) return leggings;
        if (outerVisible(i)) {
            if (!outer.dirty(i)) return outer;
            if (!inner.dirty(i)) return inner;
            if (outer.depth[i] < .9499 || inner.depth[i] < .9499) return outer.depth[i] <= inner.depth[i] ? outer : inner;
        } else if (inner.depth[i] < .9499) return inner;
        if (armorCheck && boots != null && boots.exists(i) && boots.depth[i] < .9499) return boots;
        if (armorCheck && leggings != null && leggings.exists(i) && leggings.depth[i] < .9499) return leggings;
        return outerVisible(i) ? outer : inner;
    }
    public double meanColor(IntPredicate mask) {
        double sum = 0, weights = 0;
        for (int i = 0; i < LegPixel.COUNT; i++) if (mask.test(i)) {
            SoilLayer l = target(i); if (!l.exists(i)) continue;
            double w = LegPixel.ALL.get(i).groundWeight();
            sum += SoilLayer.colorMultiplier(l.original[i]) * w; weights += w;
        }
        return weights == 0 ? 1 : sum / weights;
    }
    public void walk(double distance, double multiplier) {
        dustBudget += distance * multiplier * 1.08 / 32;
        int operations = Math.min(4096, (int) dustBudget); dustBudget -= operations;
        for (int n = 0; n < operations; n++) {
            double ceiling = Math.min(12, 3 + contacts / 45.0);
            IntPredicate area = i -> LegPixel.ALL.get(i).height() <= ceiling;
            int total = 0, covered = 0;
            for (int i = 0; i < LegPixel.COUNT; i++) if (area.test(i) && exposed(i).exists(i)) {
                total++; if (exposed(i).dirty(i)) covered++;
            }
            boolean spread = covered < total * .35;
            int chosen = pick(i -> area.test(i) && target(i).exists(i) && target(i).depth[i] < .9499 && (!spread || !exposed(i).dirty(i)), true);
            if (chosen < 0) continue;
            SoilLayer layer = target(chosen);
            // Rejection sampling applies the original color locally, without staining darker pixels preferentially.
            if (random.nextDouble() <= SoilLayer.colorMultiplier(layer.original[chosen]) / 1.08) {
                layer.hit(chosen, 0x171719, true); contacts++;
            }
        }
    }
    public void stain(boolean[] mask, double coverageIncrease, double cap, int waterColor) {
        int count = 0; for (int i = 0; i < mask.length; i++) if (mask[i] && exposed(i).exists(i)) count++;
        int channel = cap <= .5 ? 0 : 1;
        stainBudgets[channel] += count * coverageIncrease * 1.08;
        int operations = Math.min(8192, (int) stainBudgets[channel]); stainBudgets[channel] -= operations;
        // Darken biome tint: water itself is translucent, deposited sediment is much darker.
        int sediment = SoilLayer.mix(0x10120f, waterColor, .38f);
        for (int n = 0; n < operations; n++) {
            int covered = 0;
            for (int i = 0; i < mask.length; i++) if (mask[i] && exposed(i).exists(i) && exposed(i).dirty(i)) covered++;
            boolean expand = covered < Math.floor(count * cap + 1e-7);
            int p = pick(i -> mask[i] && exposed(i).exists(i) && target(i).depth[i] < .9499 && (expand ? !exposed(i).dirty(i) : exposed(i).dirty(i)), true);
            if (p < 0) continue;
            SoilLayer l = target(p);
            if (random.nextDouble() <= SoilLayer.colorMultiplier(l.original[p]) / 1.08) l.hit(p, sediment, false);
        }
    }
    private int pick(IntPredicate eligible, boolean footBias) {
        double sum = 0;
        for (int i = 0; i < LegPixel.COUNT; i++) if (eligible.test(i)) sum += footBias ? LegPixel.ALL.get(i).groundWeight() : 1;
        if (sum == 0) return -1;
        double draw = random.nextDouble() * sum;
        for (int i = 0; i < LegPixel.COUNT; i++) if (eligible.test(i)) {
            draw -= footBias ? LegPixel.ALL.get(i).groundWeight() : 1;
            if (draw <= 0) return i;
        }
        return -1;
    }
    public void setCoverage(double value) {
        for (SoilLayer layer : layers()) {
            List<Integer> eligible = new ArrayList<>();
            for (int i = 0; i < LegPixel.COUNT; i++) if (layer.exists(i)) eligible.add(i);
            eligible.sort(Comparator.<Integer>comparingDouble(i -> LegPixel.ALL.get(i).height())
                .thenComparingInt(i -> Integer.rotateLeft(i * 0x9e3779b9, 11)));
            int count = (int) Math.round(eligible.size() * value);
            for (int n = 0; n < eligible.size(); n++) {
                int i = eligible.get(n);
                if (n >= count) layer.clear(i); else if (!layer.dirty(i)) layer.hit(i, 0x171719, true);
            }
        }
    }
    public boolean setConcentration(double value) {
        boolean any = false;
        for (SoilLayer layer : layers()) { any |= layer.concentration() > 0; layer.setDepth((float) value); }
        return any;
    }
    public void shake() { for (SoilLayer l : layers()) l.shake(); }

    public static final class WashSession {
        private final Map<SoilLayer, boolean[]> seen = new IdentityHashMap<>();
        private final Random random;
        private double base, budget, travel;
        public WashSession() { this(new Random()); }
        public WashSession(long seed) { this(new Random(seed)); }
        private WashSession(Random random) { this.random = random; }
        public void observe(List<SoilLayer> layers, boolean[] mask) {
            for (SoilLayer l : layers) {
                boolean[] marked = seen.computeIfAbsent(l, ignored -> new boolean[LegPixel.COUNT]);
                for (int i = 0; i < mask.length; i++) if (mask[i] && l.exists(i) && l.dirty(i) && !marked[i]) {
                    marked[i] = true; base += l.depth[i];
                }
            }
        }
        public int wash(List<SoilLayer> layers, boolean[] mask, double distance, double fraction) {
            observe(layers, mask);
            travel += distance;
            int steps = (int) Math.floor((travel + 1e-9) / .5); travel -= steps * .5;
            budget += base * fraction * steps;
            int removed = 0;
            // Random rounds spread fading over the contact area. Each visit removes at most
            // five concentration points; a fresh 30% deposit needs six visits to disappear.
            while (budget > 1e-7) {
                List<Integer> candidates = new ArrayList<>();
                for (int i = 0; i < mask.length; i++) if (mask[i] && outermostDirty(layers, i) != null) candidates.add(i);
                if (candidates.isEmpty()) break;
                Collections.shuffle(candidates, random);
                for (int i : candidates) {
                    if (budget <= 1e-7) break;
                    SoilLayer l = outermostDirty(layers, i);
                    budget = Math.max(0, budget - l.wash(i, Math.min(.05, budget)));
                    if (!l.dirty(i)) removed++;
                }
            }
            boolean left = false;
            for (int i = 0; i < mask.length; i++) if (mask[i] && outermostDirty(layers, i) != null) { left = true; break; }
            if (!left) { base = 0; budget = 0; seen.clear(); }
            return removed;
        }
        private SoilLayer outermostDirty(List<SoilLayer> layers, int i) {
            for (SoilLayer l : layers) if (l.exists(i) && l.dirty(i)) return l;
            return null;
        }
    }
}
