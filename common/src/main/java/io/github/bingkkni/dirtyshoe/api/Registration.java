package io.github.bingkkni.dirtyshoe.api;

// 可幂等关闭的 API 注册句柄
public interface Registration extends AutoCloseable {
    // 撤销本次注册，重复或过期关闭不得影响新注册
    @Override
    void close();

    // 判断当前注册句柄是否仍处于激活状态
    boolean isActive();
}
