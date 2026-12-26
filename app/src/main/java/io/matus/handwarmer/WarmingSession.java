package io.matus.handwarmer;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

final class WarmingSession {
    private static final int MIB = 1024 * 1024;

    enum Mode {
        CPU("CPU", "All cores"),
        MEMORY("Memory", "RAM load"),
        NETWORK("Network", "Data transfer");

        final String label;
        final String description;

        Mode(String label, String description) {
            this.label = label;
            this.description = description;
        }
    }

    interface Finished {
        void onFinished(WarmingSession session, String message);
    }

    private interface Work {
        void run() throws IOException;
    }

    private final List<Thread> workers = new ArrayList<>();
    private final AtomicInteger remainingWorkers = new AtomicInteger();
    private final AtomicLong transferred = new AtomicLong();
    private final AtomicLong copied = new AtomicLong();
    private final AtomicReference<String> outcome = new AtomicReference<>();
    private final Finished finished;
    private volatile long arithmeticResult;
    private volatile int memoryResult;

    WarmingSession(EnumSet<Mode> modes, Finished finished) {
        this.finished = finished;
        if (modes.contains(Mode.CPU)) {
            addCpuWorkers();
        }
        if (modes.contains(Mode.MEMORY)) {
            addWorker("memory", this::exerciseMemory);
        }
        if (modes.contains(Mode.NETWORK)) {
            addWorker("loopback", this::exerciseLoopback);
        }
    }

    private void addCpuWorkers() {
        int count = Runtime.getRuntime().availableProcessors();
        for (int i = 0; i < count; i++) {
            long seed = i + 1;
            addWorker("cpu-" + i, () -> exerciseCpu(seed));
        }
    }

    private void addWorker(String name, Work work) {
        workers.add(new Thread(() -> {
            try {
                if (running()) {
                    work.run();
                }
            } catch (IOException | SecurityException ex) {
                if (running()) {
                    stop("Network transfer failed");
                }
            } catch (OutOfMemoryError ex) {
                stop("Stopped because memory is limited");
            } finally {
                if (remainingWorkers.decrementAndGet() == 0) {
                    String message = outcome.get();
                    finished.onFinished(this, message == null ? "Session complete" : message);
                }
            }
        }, "hand-warmer-" + name));
    }

    void start() {
        remainingWorkers.set(workers.size());
        for (Thread worker : workers) {
            worker.start();
        }
    }

    void stop(String reason) {
        if (outcome.compareAndSet(null, reason)) {
            for (Thread worker : workers) {
                worker.interrupt();
            }
        }
    }

    long transferredBytes() {
        return transferred.get();
    }

    long copiedBytes() {
        return copied.get();
    }

    private boolean running() {
        return outcome.get() == null;
    }

    private void exerciseCpu(long value) {
        while (running()) {
            for (int i = 0; i < 32_768; i++) {
                value = Long.rotateLeft(value * 6364136223846793005L + 1, 17);
                value ^= value >>> 23;
            }
            arithmeticResult = value;
        }
    }

    private void exerciseMemory() {
        byte[] source = new byte[8 * MIB];
        byte[] destination = new byte[source.length];
        int position = 0;
        while (running()) {
            source[position] += 1;
            System.arraycopy(source, position, destination, position, 256 * 1024);
            memoryResult = destination[position];
            copied.addAndGet(256 * 1024);
            position = (position + 256 * 1024) % source.length;
        }
    }

    private void exerciseLoopback() throws IOException {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        try (DatagramSocket receiver = new DatagramSocket(new InetSocketAddress(loopback, 0));
             DatagramSocket sender = new DatagramSocket(new InetSocketAddress(loopback, 0))) {
            receiver.setSoTimeout(1_000);
            byte[] payload = new byte[32 * 1024];
            DatagramPacket outgoing = new DatagramPacket(payload, payload.length,
                    loopback, receiver.getLocalPort());
            byte[] buffer = new byte[payload.length];
            DatagramPacket incoming = new DatagramPacket(buffer, buffer.length);
            while (running()) {
                sender.send(outgoing);
                receiver.receive(incoming);
                transferred.addAndGet(incoming.getLength());
            }
        }
    }

}
