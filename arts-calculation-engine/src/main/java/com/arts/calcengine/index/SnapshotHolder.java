package com.arts.calcengine.index;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.UnaryOperator;

/**
 * Shadow-index swap. Readers do a single volatile read ({@link #current()}) and never block.
 * Writers (bulk, delta, retention) are serialized among themselves, build the next snapshot
 * off to the side and publish it atomically.
 */
@Component
public class SnapshotHolder {
    private final AtomicReference<EngineSnapshot> ref = new AtomicReference<>(EngineSnapshot.EMPTY);
    private final ReentrantLock writerLock = new ReentrantLock();

    public EngineSnapshot current() {
        return ref.get();
    }

    public EngineSnapshot update(UnaryOperator<EngineSnapshot> builder) {
        writerLock.lock();
        try {
            EngineSnapshot next = builder.apply(ref.get());
            ref.set(next);
            return next;
        } finally {
            writerLock.unlock();
        }
    }
}
