package io.github.bingkkni.dirtyshoe.api.event;

// 清洗介质生效前的拦截与倍率调整回调
@FunctionalInterface
public interface WashHook {
    // 根据当前清洗上下文返回取消或倍率决策，返回空视作默认放行
    WashDecision decide(WashContext context);
}
