package com.alonmeller.slil.core.engine;

/**
 * A lock-free queue with one producer (the audio thread) and one consumer
 * (the disk writer). All blocks are allocated up front.
 */
final class RecQueue {
    private final RecBlock[] ring;
    private final int mask;
    private volatile long head, tail;

    RecQueue(int capacityPow2) {
        ring = new RecBlock[capacityPow2];
        mask = capacityPow2 - 1;
        for (int i = 0; i < ring.length; i++) ring[i] = new RecBlock();
    }

    /** Producer: the next free block, or null when the writer has fallen too far behind. */
    RecBlock claim() {
        if (head - tail >= ring.length) return null;
        return ring[(int) (head & mask)];
    }

    /** Producer: hands the claimed block to the writer. */
    void publish() { head = head + 1; }

    /** Consumer: the oldest waiting block, or null. */
    RecBlock peek() {
        if (tail == head) return null;
        return ring[(int) (tail & mask)];
    }

    /** Consumer: done with the block returned by {@link #peek}. */
    void release() { tail = tail + 1; }

    int size() { return (int) (head - tail); }

    int free() { return ring.length - size(); }
}
