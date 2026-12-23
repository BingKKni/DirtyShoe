package io.github.bingkkni.dirtyshoe.core.protocol;

// 跨加载器共享的指令权限节点定义
public enum DirtyPermission {
    HELP(1, "help", "dirtyshoe.help", true),
    CURRENT(2, "current", "dirtyshoe.current", true),
    ARMOR_CHECK(3, "armorcheck", "dirtyshoe.armorcheck", false),
    SET(4, "set", "dirtyshoe.set", false),
    EFFECT(5, "effect", "dirtyshoe.effect", false);

    // 权限通配符常量
    public static final class Const {
        public static final String WILDCARD_NODE = "dirtyshoe.*"; // 模组全局通配权限节点

        private Const() {}
    }

    public final int code;
    public final String id;
    public final String node;
    public final boolean defaultAllowInMultiplayer;

    // 初始化权限枚举的整型编码、节点后缀、完整节点名与多人默认放行策略
    DirtyPermission(int code, String id, String node, boolean defaultAllowInMultiplayer) {
        this.code = code;
        this.id = id;
        this.node = node;
        this.defaultAllowInMultiplayer = defaultAllowInMultiplayer;
    }

    // 根据协议指令操作码映射对应的权限节点，未知操作码返回 null
    public static DirtyPermission forAction(byte actionType) {
        return switch (actionType) {
            case DirtyShoeProtocol.Action.SET_COVERAGE, DirtyShoeProtocol.Action.SET_CONCENTRATION -> SET;
            case DirtyShoeProtocol.Action.EFFECT_WET, DirtyShoeProtocol.Action.EFFECT_DRY -> EFFECT;
            case DirtyShoeProtocol.Action.ARMOR_CHECK -> ARMOR_CHECK;
            case DirtyShoeProtocol.Action.HELP -> HELP;
            case DirtyShoeProtocol.Action.CURRENT -> CURRENT;
            default -> null;
        };
    }
}
