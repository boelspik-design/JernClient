package com.jernclient.basefinder;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Collects straight enclosed corridors found per chunk and merges pieces that touch across
 * chunk borders into long tunnels.
 *   axis 0: runs along X (fixedA = y, fixedB = z)
 *   axis 1: runs along Z (fixedA = y, fixedB = x)
 *   axis 2: vertical shaft (fixedA = x, fixedB = z, runs along Y)
 */
public final class TunnelTracker {
    public record Seg(int axis, int fixedA, int fixedB, int a, int b, int hw, int hh) {
        public int length() { return b - a + 1; }
    }

    private record Key(int axis, int fa, int fb, int hw, int hh) {}

    private final Map<Key, TreeMap<Integer, Integer>> map = new HashMap<>();
    private boolean dirty;

    public boolean consumeDirty() {
        boolean d = dirty;
        dirty = false;
        return d;
    }

    public void add(int axis, int fa, int fb, int hw, int hh, int a, int b) {
        TreeMap<Integer, Integer> t = map.computeIfAbsent(new Key(axis, fa, fb, hw, hh), k -> new TreeMap<>());
        int s = a, e = b;
        Map.Entry<Integer, Integer> prev = t.floorEntry(s);
        if (prev != null && prev.getValue() >= s - 1) {
            if (prev.getValue() >= e) return; // already covered
            s = prev.getKey();
            e = Math.max(e, prev.getValue());
            t.remove(prev.getKey());
        }
        while (true) {
            Map.Entry<Integer, Integer> nx = t.ceilingEntry(s);
            if (nx == null || nx.getKey() > e + 1) break;
            e = Math.max(e, nx.getValue());
            t.remove(nx.getKey());
        }
        t.put(s, e);
        dirty = true;
    }

    /** Tunnels long enough to be considered deliberate. */
    public List<Seg> qualified(int minLen, int minVertical) {
        List<Seg> out = new ArrayList<>();
        for (Map.Entry<Key, TreeMap<Integer, Integer>> en : map.entrySet()) {
            Key k = en.getKey();
            int need = k.axis() == 2 ? minVertical : (k.hw() == 0 ? minLen : (int) (minLen * 1.2f));
            for (Map.Entry<Integer, Integer> iv : en.getValue().entrySet()) {
                int len = iv.getValue() - iv.getKey() + 1;
                if (len >= need) out.add(new Seg(k.axis(), k.fa(), k.fb(), iv.getKey(), iv.getValue(), k.hw(), k.hh()));
            }
        }
        return out;
    }

    /** Evidence per chunk: longer and wider tunnels count more. */
    public static Map<Long, Float> chunkEvidence(List<Seg> segs) {
        Map<Long, Float> out = new HashMap<>();
        for (Seg s : segs) {
            float factor = s.axis() == 2 ? 0.25f : (s.hw() == 0 ? 0.35f : 0.45f);
            if (s.axis() == 2) {
                long k = BaseFinder.key(Math.floorDiv(s.fixedA(), 16), Math.floorDiv(s.fixedB(), 16));
                out.merge(k, s.length() * factor, Float::sum);
                continue;
            }
            int fixedChunk = Math.floorDiv(s.fixedB(), 16);
            for (int c = Math.floorDiv(s.a(), 16); c <= Math.floorDiv(s.b(), 16); c++) {
                int lo = Math.max(s.a(), c * 16), hi = Math.min(s.b(), c * 16 + 15);
                if (hi < lo) continue;
                long k = s.axis() == 0 ? BaseFinder.key(c, fixedChunk) : BaseFinder.key(fixedChunk, c);
                out.merge(k, (hi - lo + 1) * factor, Float::sum);
            }
        }
        return out;
    }
}
