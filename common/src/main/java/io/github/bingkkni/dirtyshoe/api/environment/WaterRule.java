package io.github.bingkkni.dirtyshoe.api.environment;

// 按方块格执行的动态水体分类规则回调
@FunctionalInterface
public interface WaterRule {
    // 根据方块位置与默认分类返回覆盖决策，返回空视作保持默认
    WaterDecision evaluate(WaterContext context);
}
