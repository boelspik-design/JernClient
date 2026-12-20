package com.jernclient.basefinder;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class DimData {
    final String key;
    final Dim dim;
    final Map<Long, ChunkResult> results = new HashMap<>();
    final Map<Long, float[]> sigField = new HashMap<>();
    final Set<Long> pending = new HashSet<>();
    final Map<Long, Integer> regionCounts = new HashMap<>();
    final Map<Long, Float> entityEvidence = new HashMap<>();
    final TunnelTracker tunnels = new TunnelTracker();
    Map<Long, Float> tunnelEvidence = new HashMap<>();
    List<TunnelTracker.Seg> tunnelSegs = new ArrayList<>();
    List<Finding> findings = new ArrayList<>();
    boolean dirty;

    DimData(String key) {
        this.key = key;
        this.dim = Dim.of(key);
    }
}
