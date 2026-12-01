package io.github.bingkkni.dirtyshoe.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** One logical texel of a standard 4 x 12 x 4 player leg, independent of texture resolution. */
public final class LegPixel {
    public static final int PER_LEG = 224;
    public static final int COUNT = PER_LEG * 2;
    public static final List<LegPixel> ALL = build();

    private final int leg;
    private final int u;
    private final int v;
    private final double x;
    private final double height;
    private final double z;
    private final boolean sole;

    public LegPixel(int leg, int u, int v, double x, double height, double z, boolean sole) {
        this.leg = leg;
        this.u = u;
        this.v = v;
        this.x = x;
        this.height = height;
        this.z = z;
        this.sole = sole;
    }

    public int leg() { return leg; }
    public int u() { return u; }
    public int v() { return v; }
    public double x() { return x; }
    public double height() { return height; }
    public double z() { return z; }
    public boolean sole() { return sole; }

    private static List<LegPixel> build() {
        List<LegPixel> pixels = new ArrayList<LegPixel>();
        for (int leg = 0; leg < 2; leg++) {
            for (int face = 0; face < 4; face++) {
                for (int y = 0; y < 12; y++) {
                    for (int x = 0; x < 4; x++) {
                        double a = x - 1.5;
                        double px;
                        double pz;
                        switch (face) {
                            case 0: px = -2; pz = -a; break;
                            case 1: px = a; pz = -2; break;
                            case 2: px = 2; pz = a; break;
                            default: px = -a; pz = 2; break;
                        }
                        pixels.add(new LegPixel(leg, face * 4 + x, 4 + y, px, 11.5 - y, pz, false));
                    }
                }
            }
            for (int side = 0; side < 2; side++) {
                for (int z = 0; z < 4; z++) {
                    for (int x = 0; x < 4; x++) {
                        pixels.add(new LegPixel(leg, 4 + side * 4 + x, z, x - 1.5, side == 0 ? 12 : 0, z - 1.5, side == 1));
                    }
                }
            }
        }
        return Collections.unmodifiableList(pixels);
    }

    public int skinU(boolean outer) { return u + (leg == 1 && !outer ? 16 : 0); }
    public int skinV(boolean outer) { return v + (leg == 0 ? (outer ? 32 : 16) : 48); }
    public double groundWeight() { return sole ? 8 : Math.exp(-height / 2.8) + 0.025; }
}
