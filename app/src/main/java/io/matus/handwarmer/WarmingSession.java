package io.matus.handwarmer;

import android.net.Network;

import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.util.ArrayList;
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
        void run() throws IOException, InterruptedException;
    }

    final Mode mode;
    private final List<Thread> workers = new ArrayList<>();
    private final AtomicInteger remainingWorkers = new AtomicInteger();
    private final AtomicLong transferred = new AtomicLong();
    private final AtomicLong copied = new AtomicLong();
    private final AtomicReference<String> outcome = new AtomicReference<>();
    private final Finished finished;
    private volatile long arithmeticResult;
    private volatile int memoryResult;

    WarmingSession(Mode mode, Network wifi, URL downloadUrl, Finished finished) {
        this.mode = mode;
        this.finished = finished;

        switch (mode) {
            case CPU -> addCpuWorkers();
            case MEMORY -> addWorker("memory", this::exerciseMemory);
            case NETWORK -> {
                if (downloadUrl == null) {
                    addWorker("loopback", this::exerciseLoopback);
                } else {
                    addWorker("download", () -> download(wifi, downloadUrl));
                }
            }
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
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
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

    private void download(Network wifi, URL url) throws IOException, InterruptedException {
        byte[] buffer = new byte[64 * 1024];
        while (running()) {
            HttpURLConnection connection = (HttpURLConnection) wifi.openConnection(url, Proxy.NO_PROXY);
            try {
                connection.setConnectTimeout(2_000);
                connection.setReadTimeout(1_000);
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setRequestProperty("Accept-Encoding", "identity");

                int status = connection.getResponseCode();
                if (status < 200 || status >= 300) {
                    stop("Download returned HTTP " + status);
                    return;
                }
                try (InputStream input = connection.getInputStream()) {
                    boolean receivedData = false;
                    while (running()) {
                        int count = input.read(buffer);
                        if (count == -1) {
                            if (!receivedData) {
                                stop("The download was empty");
                            }
                            break;
                        }
                        receivedData = true;
                        transferred.addAndGet(count);
                    }
                }
            } finally {
                connection.disconnect();
            }
            if (running()) {
                Thread.sleep(250);
            }
        }
    }
}
