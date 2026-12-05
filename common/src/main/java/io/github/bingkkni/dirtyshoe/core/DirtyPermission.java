package io.github.bingkkni.dirtyshoe.core;

import static io.github.bingkkni.dirtyshoe.core.DirtyShoeProtocol.*;

/** Coarse-grained DirtyShoe command permission nodes shared across all loaders. */
public enum DirtyPermission {
    HELP("help", "dirtyshoe.help", true),
    CURRENT("current", "dirtyshoe.current", true),
    ARMOR_CHECK("armorcheck", "dirtyshoe.armorcheck", false),
    SET("set", "dirtyshoe.set", false),
    EFFECT("effect", "dirtyshoe.effect", false);

    public static final String WILDCARD_NODE = "dirtyshoe.*";

    public final String id;
    public final String node;
    public final boolean defaultAllowInMultiplayer;

    DirtyPermission(String id, String node, boolean defaultAllowInMultiplayer) {
        this.id = id;
        this.node = node;
        this.defaultAllowInMultiplayer = defaultAllowInMultiplayer;
    }

    public static DirtyPermission forAction(byte actionType) {
        switch (actionType) {
            case ACTION_SET_COVERAGE:
            case ACTION_SET_CONCENTRATION:
                return SET;
            case ACTION_EFFECT_WET:
            case ACTION_EFFECT_DRY:
                return EFFECT;
            case ACTION_ARMOR_CHECK:
                return ARMOR_CHECK;
            case ACTION_HELP:
                return HELP;
            case ACTION_CURRENT:
                return CURRENT;
            default:
                return null;
        }
    }
}
