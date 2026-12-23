package io.github.bingkkni.dirtyshoe.core;

import java.util.Arrays;
import java.util.function.IntPredicate;

public final class SoilLayer {
    public final float[] depth = new float[LegPixel.COUNT];
    public final float[] loose = new float[LegPixel.COUNT];
    public final int[] tint = new int[LegPixel.COUNT];
    public final int[] original = new int[LegPixel.COUNT];
    private final byte[] hits = new byte[LegPixel.COUNT];
    private int dirtyCount;
    public long version;

    public SoilLayer() { Arrays.fill(original, 0xffb6a58d); Arrays.fill(tint, 0x171719); }
    public int hits(int i) { return i >= 0 && i < hits.length ? hits[i] & 255 : 0; }
    public int dirtyCount() { return dirtyCount; }
    public void restorePixel(int i, float d, float l, int rgb, int h) {
        if (i < 0 || i >= depth.length) return;
        boolean wasDirty = dirty(i);
        depth[i] = clamp(d);
        loose[i] = Math.min(depth[i], clamp(l));
        tint[i] = rgb & 0xffffff;
        hits[i] = (byte) Math.max(0, Math.min(255, h));
        boolean nowDirty = dirty(i);
        if (!wasDirty && nowDirty) dirtyCount++;
        else if (wasDirty && !nowDirty) dirtyCount--;
        version++;
    }
    private static float clamp(float value) { return Float.isNaN(value) ? 0 : Math.max(0, Math.min(1, value)); }
    public void copyFrom(SoilLayer other) {
        System.arraycopy(other.depth, 0, depth, 0, depth.length);
        System.arraycopy(other.loose, 0, loose, 0, loose.length);
        System.arraycopy(other.tint, 0, tint, 0, tint.length);
        System.arraycopy(other.hits, 0, hits, 0, hits.length);
        dirtyCount = other.dirtyCount;
        version++;
    }
    /** Updates visual pixels in-place; bumps version only if any dirty state, depth, or tint actually changed. */
    public boolean copyVisualIfChanged(SoilLayer incoming) {
        if (incoming == null) {
            if (dirtyCount == 0) return false;
            clear();
            return true;
        }
        boolean changed = dirtyCount != incoming.dirtyCount;
        if (!changed) {
            for (int i = 0; i < depth.length; i++) {
                boolean d1 = dirty(i), d2 = incoming.dirty(i);
                if (d1 != d2 || (d2 && (depth[i] != incoming.depth[i] || tint[i] != incoming.tint[i]))) {
                    changed = true;
                    break;
                }
            }
        }
        if (!changed) return false;
        System.arraycopy(incoming.depth, 0, depth, 0, depth.length);
        Arrays.fill(loose, 0);
        System.arraycopy(incoming.tint, 0, tint, 0, tint.length);
        Arrays.fill(hits, (byte) 0);
        dirtyCount = incoming.dirtyCount;
        for (int i = 0; i < depth.length; i++) {
            if (dirty(i) && !exists(i)) original[i] = 0xffb6a58d;
        }
        version++;
        return true;
    }
    public boolean isEmpty() { return dirtyCount == 0; }
    public boolean hasVisibleSoil() {
        if (dirtyCount == 0) return false;
        for (int i = 0; i < depth.length; i++) if (exists(i) && dirty(i)) return true;
        return false;
    }
    /** Remote skin AND armor texels must remain renderable even before texture sampling. */
    public void applyVisualPixel(int i, float d, int rgb) {
        if (i < 0 || i >= depth.length) return;
        restorePixel(i, d, 0, rgb, 0);
        if (dirty(i) && !exists(i)) original[i] = 0xffb6a58d;
    }
    public boolean exists(int i) { return (original[i] >>> 24) >= 16; }
    public boolean dirty(int i) { return depth[i] > 0.00001f; }
    public double coverage(IntPredicate mask) {
        int total = 0, dirty = 0;
        for (int i = 0; i < depth.length; i++) if (exists(i) && mask.test(i)) { total++; if (dirty(i)) dirty++; }
        return total == 0 ? 0 : (double) dirty / total;
    }
    public double concentration() {
        if (dirtyCount == 0) return 0;
        double sum = 0; int n = 0;
        for (int i = 0; i < depth.length; i++) if (exists(i) && dirty(i)) { sum += depth[i]; n++; }
        return n == 0 ? 0 : sum / n;
    }
    public int count(IntPredicate mask) {
        int n = 0; for (int i = 0; i < depth.length; i++) if (exists(i) && mask.test(i)) n++; return n;
    }
    public void hit(int i, int color, boolean floating) {
        int hit = Byte.toUnsignedInt(hits[i]);
        float increment = hit == 0 ? .30f : hit < 3 ? .20f : .05f;
        add(i, increment, color, floating);
        hits[i] = (byte) Math.min(127, hit + 1);
    }
    private void add(int i, float increment, int color, boolean floating) {
        float before = depth[i];
        float after = Math.min(.95f, before + increment);
        if (after <= before) return;
        boolean wasDirty = dirty(i);
        float f = (after - before) / after;
        tint[i] = mix(tint[i], color, f);
        depth[i] = after;
        if (floating) loose[i] += (after - before) * .3f;
        if (!wasDirty && dirty(i)) dirtyCount++;
        version++;
    }
    /** Remove deposited material while preserving its loose/adhered proportion. */
    public double wash(int i, double amount) {
        float before = depth[i];
        if (amount <= 0 || !dirty(i)) return 0;
        float after = (float) (before - amount);
        if (amount >= before - 1e-7 || !(after > 0.00001f)) { clear(i); return before; }
        depth[i] = after;
        loose[i] *= after / before;
        hits[i] = (byte) (after < .3 ? 1 : after < .5 ? 2 : after < .7 ? 3 : 4);
        version++;
        return before - after;
    }
    public void clear(int i) {
        if (dirty(i)) dirtyCount--;
        depth[i] = 0; loose[i] = 0; hits[i] = 0; version++;
    }
    public void clear() {
        Arrays.fill(depth, 0); Arrays.fill(loose, 0); Arrays.fill(hits, (byte) 0);
        dirtyCount = 0; version++;
    }
    public void shake() {
        if (dirtyCount == 0) return;
        for (int i = 0; i < depth.length; i++) if (loose[i] > 0) {
            boolean wasDirty = dirty(i);
            float loss = loose[i] * .005f;
            loose[i] -= loss; depth[i] -= loss;
            if (wasDirty && !dirty(i)) { dirtyCount--; depth[i] = 0; loose[i] = 0; hits[i] = 0; }
            version++;
        }
    }
    public void setDepth(float value) {
        for (int i = 0; i < depth.length; i++) if (dirty(i)) {
            if (!(value > 0.00001f)) { clear(i); continue; }
            depth[i] = value;
            loose[i] = Math.min(loose[i], value * .3f);
            hits[i] = (byte) (value < .3 ? 1 : value < .5 ? 2 : value < .7 ? 3 : 4);
        }
        version++;
    }
    public static int mix(int a, int b, float f) {
        int r = Math.round(((a >> 16) & 255) * (1 - f) + ((b >> 16) & 255) * f);
        int g = Math.round(((a >> 8) & 255) * (1 - f) + ((b >> 8) & 255) * f);
        int bl = Math.round((a & 255) * (1 - f) + (b & 255) * f);
        return r << 16 | g << 8 | bl;
    }
    public static double colorMultiplier(int argb) {
        double r = (argb >> 16 & 255) / 255.0, g = (argb >> 8 & 255) / 255.0, b = (argb & 255) / 255.0;
        double brightness = .2126 * r + .7152 * g + .0722 * b;
        // Warm, moderately saturated skin tones take precedence over light beige / dark brown.
        boolean warmSkin = r > .48 && r > g && g > b && r - g < .28 && g - b < .24 && b > .22 && brightness > .43;
        if (warmSkin) return 1;
        if (brightness > .78 && Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) < .22) return 1.08;
        if (brightness < .24 || (r > g && g >= b && brightness < .43)) return .86;
        return 1;
    }
}
