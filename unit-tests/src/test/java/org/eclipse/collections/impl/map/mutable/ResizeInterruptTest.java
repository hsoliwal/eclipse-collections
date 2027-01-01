/*
 * Copyright (c) 2026 Hitesh Soliwal and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * and Eclipse Distribution License v. 1.0 which accompany this distribution.
 * The Eclipse Public License is available at http://www.eclipse.org/legal/epl-v10.html
 * and the Eclipse Distribution License is available at
 * http://www.eclipse.org/org/documents/edl-v10.php.
 */
package org.eclipse.collections.impl.map.mutable;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Verifies that the resize wait completes before restoring the calling thread's status. */
public class ResizeInterruptTest
{
    private static final long TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(10);

    @Test
    public void regularPreInterruptedWaiter() throws Exception
    {
        verifyWait(ConcurrentHashMap.class, true);
    }

    @Test
    public void unsafePreInterruptedWaiter() throws Exception
    {
        verifyWait(ConcurrentHashMapUnsafe.class, true);
    }

    @Test
    public void regularInterruptedDuringWait() throws Exception
    {
        verifyWait(ConcurrentHashMap.class, false);
    }

    @Test
    public void unsafeInterruptedDuringWait() throws Exception
    {
        verifyWait(ConcurrentHashMapUnsafe.class, false);
    }

    @Test
    public void regularCompletedResize() throws Exception
    {
        verifyCompleted(ConcurrentHashMap.class);
    }

    @Test
    public void unsafeCompletedResize() throws Exception
    {
        verifyCompleted(ConcurrentHashMapUnsafe.class);
    }

    @Test
    public void regularConcurrentPuts() throws Exception
    {
        verifyPuts(ConcurrentHashMap.newMap(2));
    }

    @Test
    public void unsafeConcurrentPuts() throws Exception
    {
        verifyPuts(ConcurrentHashMapUnsafe.newMap(2));
    }

    private static Object resizeContainer(Class<?> owner) throws Exception
    {
        Class<?> type = Class.forName(owner.getName() + "$ResizeContainer");
        Class<?> array = owner == ConcurrentHashMap.class ? AtomicReferenceArray.class : Object[].class;
        Constructor<?> constructor = type.getDeclaredConstructor(array, int.class);
        constructor.setAccessible(true);
        Object next = owner == ConcurrentHashMap.class ? new AtomicReferenceArray<>(4) : new Object[4];
        return constructor.newInstance(next, 2);
    }

    private static void invoke(Object container, String name) throws Exception
    {
        Method method = container.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(container);
    }

    private static void awaitState(Thread worker, Thread.State expected) throws InterruptedException
    {
        long deadline = System.nanoTime() + TIMEOUT_NANOS;
        while (worker.getState() != expected && worker.isAlive() && System.nanoTime() < deadline)
        {
            Thread.sleep(1L);
        }
        assertEquals(expected, worker.getState(), "worker must reach " + expected);
    }

    private static void verifyWait(Class<?> owner, boolean initiallyInterrupted) throws Exception
    {
        Object container = resizeContainer(owner);
        invoke(container, "incrementResizer");
        AtomicReference<Throwable> error = new AtomicReference<>();
        AtomicBoolean restored = new AtomicBoolean(false);
        AtomicBoolean completed = new AtomicBoolean(false);
        Thread plain = new Thread(() -> {
            try
            {
                invoke(container, "waitForAllResizers");
                assertFalse(Thread.currentThread().isInterrupted(), "uninterrupted waiter");
            }
            catch (Throwable e)
            {
                error.compareAndSet(null, e);
            }
        });
        Thread worker = new Thread(() -> {
            try
            {
                if (initiallyInterrupted)
                {
                    Thread.currentThread().interrupt();
                }
                invoke(container, "waitForAllResizers");
                restored.set(Thread.currentThread().isInterrupted());
                completed.set(true);
            }
            catch (Throwable e)
            {
                error.compareAndSet(null, e);
            }
        });
        plain.setDaemon(true);
        worker.setDaemon(true);
        plain.start();
        worker.start();
        boolean firstReleased = false;
        try
        {
            awaitState(plain, Thread.State.WAITING);
            awaitState(worker, Thread.State.WAITING);
            for (int i = 0; i < 2; i++)
            {
                synchronized (container)
                {
                    worker.interrupt();
                    // Object.wait must reacquire this monitor before returning or throwing.
                    awaitState(worker, Thread.State.BLOCKED);
                }
                awaitState(worker, Thread.State.WAITING);
            }
            invoke(container, "decrementResizerAndNotify");
            firstReleased = true;
            assertFalse(completed.get(), "one active resizer must still prevent completion");
            assertTrue(plain.isAlive());
        }
        finally
        {
            if (!firstReleased)
            {
                invoke(container, "decrementResizerAndNotify");
            }
            invoke(container, "decrementResizerAndNotify");
            worker.join(TimeUnit.NANOSECONDS.toMillis(TIMEOUT_NANOS));
            plain.join(TimeUnit.NANOSECONDS.toMillis(TIMEOUT_NANOS));
        }
        assertFalse(worker.isAlive(), "interrupted waiter must complete after final release");
        assertFalse(plain.isAlive(), "uninterrupted waiter must complete after final release");
        assertNull(error.get());
        assertTrue(completed.get());
        assertTrue(restored.get(), "resize wait must preserve interruption for the caller");
    }

    private static void verifyCompleted(Class<?> owner) throws Exception
    {
        Object container = resizeContainer(owner);
        invoke(container, "decrementResizerAndNotify");
        Thread.currentThread().interrupt();
        try
        {
            invoke(container, "waitForAllResizers");
            assertTrue(Thread.currentThread().isInterrupted());
        }
        finally
        {
            Thread.interrupted();
        }
    }

    private static void verifyPuts(Map<Integer, Integer> map) throws Exception
    {
        int threads = 4;
        int puts = 4096;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread[] workers = new Thread[threads];
        for (int t = 0; t < threads; t++)
        {
            int base = t * puts;
            workers[t] = new Thread(() -> {
                try
                {
                    ready.countDown();
                    assertTrue(go.await(10, TimeUnit.SECONDS));
                    Thread.currentThread().interrupt();
                    for (int i = 0; i < puts; i++)
                    {
                        assertNull(map.put(base + i, base + i));
                    }
                    assertTrue(Thread.currentThread().isInterrupted());
                }
                catch (Throwable e)
                {
                    error.compareAndSet(null, e);
                }
            });
            workers[t].setDaemon(true);
            workers[t].start();
        }
        try
        {
            assertTrue(ready.await(10, TimeUnit.SECONDS));
        }
        finally
        {
            go.countDown();
        }
        for (Thread worker : workers)
        {
            worker.join(TimeUnit.NANOSECONDS.toMillis(TIMEOUT_NANOS));
            assertFalse(worker.isAlive());
        }
        assertNull(error.get());
        assertEquals(threads * puts, map.size());
        for (int i = 0; i < threads * puts; i++)
        {
            assertEquals(i, map.get(i));
        }
    }
}
