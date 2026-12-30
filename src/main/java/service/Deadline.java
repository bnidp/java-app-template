package service;

import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Interrupts the thread of a request that takes too long: whatever it waits for ends with an exception, for which
 * {@link Problems} answers 503. Code that computes without ever waiting has to ask {@link Thread#isInterrupted}.
 */
final class Deadline implements AutoCloseable {

    /** The name of the request's attribute. */
    static final String ATTRIBUTE = Deadline.class.getName();

    private static final ScheduledThreadPoolExecutor TIMER = newTimer();

    private final Thread thread = Thread.currentThread();
    private final ScheduledFuture<?> alarm;
    private boolean expired;
    private boolean closed;

    Deadline(Duration limit) {
        alarm = TIMER.schedule(this::expire, limit.toMillis(), TimeUnit.MILLISECONDS);
    }

    synchronized boolean hasExpired() {
        return expired;
    }

    /** From now on the thread is not interrupted any more, and an interrupt that nothing noticed is forgotten. */
    @Override
    public synchronized void close() {
        closed = true;
        alarm.cancel(false);
        if (expired) {
            Thread.interrupted();
        }
    }

    private synchronized void expire() {
        if (!closed) {
            expired = true;
            thread.interrupt();
        }
    }

    private static ScheduledThreadPoolExecutor newTimer() {
        var timer = new ScheduledThreadPoolExecutor(
                1, Thread.ofPlatform().daemon().name("deadline").factory());
        timer.setRemoveOnCancelPolicy(true);
        return timer;
    }
}
