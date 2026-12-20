package com.jernclient.basefinder;

public final class ChunkResult {
    public final int cx, cz;
    public final float[] raw = new float[Cat.N];     // block evidence (TUNNEL slot unused here)
    public final float[] adj = new float[Cat.N];     // after natural-structure discount and soft cap
    public float entity;                             // entity evidence (item frames, armor stands...)
    public float tunnel;                             // tunnel evidence assigned during rescoring
    public float score;
    public float discount;                           // 0..1 how much of this chunk looks natural
    public long bestPos;                             // BlockPos.asLong of strongest single block
    public float bestW;
    public int sigMask;

    public ChunkResult(int cx, int cz) {
        this.cx = cx;
        this.cz = cz;
    }
}
