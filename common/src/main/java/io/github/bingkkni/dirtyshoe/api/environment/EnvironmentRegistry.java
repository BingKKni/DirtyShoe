package io.github.bingkkni.dirtyshoe.api.environment;

import io.github.bingkkni.dirtyshoe.api.Registration;

// 静态方块倍率覆写、动态地表规则与动态水体分类规则注册表
public interface EnvironmentRegistry {
    // 注册静态方块沾灰倍率覆写，注册与注销均立即失效服务端方块缓存
    Registration registerGroundFactor(Object owner, String blockId, double factor);

    // 注册动态地表倍率规则，在静态缓存查表后求值且不污染缓存
    Registration registerGroundRule(Object owner, String id, GroundRule rule);

    // 注册按方块格求值的水体分类规则，无规则时不产生额外查询开销
    Registration registerWaterRule(Object owner, String id, WaterRule rule);
}
