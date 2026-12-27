package io.github.bingkkni.dirtyshoe.core.storage;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 验证文件队列强停后的任务终态和重启行为
class AtomicFilesTest {
    // 占住唯一工作线程，确保强停时后续任务仍在队列内
    @Test
    @Timeout(10)
    void cancelPendingOnShutdown() throws Exception {
        CountDownLatch block = new CountDownLatch(1);
        CompletableFuture<Thread> started = new CompletableFuture<>();
        CompletableFuture<Integer> first;
        CompletableFuture<Integer> second;
        Thread worker;

        AtomicFiles.runIoAsync(() -> {
            started.complete(Thread.currentThread());
            try {
                block.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return null;
        });
        worker = started.get(3, TimeUnit.SECONDS);
        try {
            first = AtomicFiles.runIoAsync(() -> 1);
            second = AtomicFiles.runIoAsync(() -> 2);
            assertThrows(IllegalStateException.class, () -> AtomicFiles.shutdown(0));
            assertTrue(first.isDone() && first.isCancelled());
            assertTrue(second.isDone() && second.isCancelled());
        } finally {
            block.countDown();
            worker.join(3000);
            assertFalse(worker.isAlive());
            AtomicFiles.start();
        }
        assertEquals(42, AtomicFiles.runIoAsync(() -> 42).join());
    }
}
