package com.jernclient.deepscan;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Adaptive online-learning memory and persistent JSON store for DeepScan.
 * Learns per-category centroids and bounded feature weights from previous
 * large finds (and optional confirm/reject feedback).
 */
public final class DeepScanBrain {
    public static final int FEATURE_COUNT = 12;

    // Feature indices
    public static final int F_DOUBLE_CHEST = 0;
    public static final int F_SHULKER = 1;
    public static final int F_BARREL_SHELF = 2;
    public static final int F_HOPPER = 3;
    public static final int F_STORAGE_ALIGN = 4;
    public static final int F_FARM_SCALE = 5;
    public static final int F_FARM_INFRA = 6;
    public static final int F_FARM_ALIGN = 7;
    public static final int F_DISP_DROP = 8;
    public static final int F_CONTROLS = 9;
    public static final int F_REDSTONE = 10;
    public static final int F_DEPTH = 11;

    private static final double MIN_WEIGHT = 0.30;
    private static final double MAX_WEIGHT = 2.50;
    private static final double AUTO_LEARN_LR = 0.08;
    private static final double CONFIRM_LEARN_LR = 0.25;
    private static final int MERGE_PAD = 12;
    private static final int MAX_STORED_FINDS = 160;
    private static final int MAX_RECENT_SIM = 40;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public enum BaseType {
        STASH("STASH", 0xFFAA00),
        FARM("FARM", 0x4ADE80),
        GAMBLE("GAMBLE", 0xF472B6);

        private final String label;
        private final int rgb;

        BaseType(String label, int rgb) {
            this.label = label;
            this.rgb = rgb;
        }

        public String label() {
            return label;
        }

        public int rgb() {
            return rgb;
        }
    }

    public enum FindStatus {
        AUTO,
        CONFIRMED,
        REJECTED
    }

    public record Candidate(
            String dimension,
            BaseType type,
            double baseConfidence,
            int minX,
            int minY,
            int minZ,
            int maxX,
            int maxY,
            int maxZ,
            String summary,
            double[] features
    ) {}

    public record StoredFind(
            String id,
            String dimension,
            BaseType type,
            FindStatus status,
            double confidence,
            double matchPct,
            int minX,
            int minY,
            int minZ,
            int maxX,
            int maxY,
            int maxZ,
            String summary,
            double[] features,
            boolean learned,
            long firstSeenMs,
            long lastSeenMs
    ) {
        public double centerX() {
            return (minX + maxX) * 0.5;
        }

        public double centerY() {
            return (minY + maxY) * 0.5;
        }

        public double centerZ() {
            return (minZ + maxZ) * 0.5;
        }
    }

    public record EvalOutcome(
            StoredFind find,
            boolean shouldAlert,
            boolean isNew,
            boolean autoLearned,
            double matchPct,
            double finalConfidence
    ) {}

    private static final class CategoryProfile {
        double[] centroid;
        double[] weights;
        int positiveCount;
        int negativeCount;

        CategoryProfile(double[] centroid, double[] weights, int positiveCount, int negativeCount) {
            this.centroid = centroid;
            this.weights = weights;
            this.positiveCount = positiveCount;
            this.negativeCount = negativeCount;
        }
    }

    private final Path file;
    private final Map<BaseType, CategoryProfile> profiles = new EnumMap<>(BaseType.class);
    private final Map<String, StoredFind> finds = new LinkedHashMap<>();
    private boolean dirty = false;

    public DeepScanBrain() {
        this.file = FabricLoader.getInstance()
                .getConfigDir()
                .resolve("jernclient")
                .resolve("deepscan_brain.json");
        initDefaultProfiles();
        load();
    }

    private void initDefaultProfiles() {
        profiles.put(BaseType.STASH, new CategoryProfile(
                new double[]{0.55, 0.35, 0.45, 0.45, 0.72, 0.05, 0.05, 0.05, 0.05, 0.05, 0.12, 0.68},
                new double[]{1.25, 1.50, 1.05, 1.15, 1.30, 0.35, 0.35, 0.35, 0.35, 0.35, 0.50, 0.90},
                0, 0
        ));
        profiles.put(BaseType.FARM, new CategoryProfile(
                new double[]{0.12, 0.05, 0.08, 0.35, 0.15, 0.70, 0.60, 0.75, 0.08, 0.05, 0.18, 0.60},
                new double[]{0.45, 0.35, 0.40, 0.95, 0.45, 1.45, 1.25, 1.35, 0.40, 0.35, 0.55, 0.85},
                0, 0
        ));
        profiles.put(BaseType.GAMBLE, new CategoryProfile(
                new double[]{0.10, 0.05, 0.08, 0.25, 0.15, 0.02, 0.02, 0.02, 0.62, 0.65, 0.70, 0.62},
                new double[]{0.40, 0.35, 0.40, 0.70, 0.45, 0.30, 0.30, 0.30, 1.45, 1.40, 1.35, 0.80},
                0, 0
        ));
    }

    public synchronized List<StoredFind> allFinds() {
        return List.copyOf(finds.values());
    }

    public synchronized int learnedExampleCount() {
        int sum = 0;
        for (CategoryProfile p : profiles.values()) sum += p.positiveCount;
        return sum;
    }

    public synchronized int rejectedCount() {
        int sum = 0;
        for (CategoryProfile p : profiles.values()) sum += p.negativeCount;
        return sum;
    }

    public synchronized void resetBrain() {
        initDefaultProfiles();
        finds.clear();
        dirty = true;
        save();
    }

    public synchronized EvalOutcome evaluateAndStore(
            Candidate cand,
            double minAlertConf,
            boolean useLearning,
            boolean autoLearn,
            double autoLearnMinConf,
            long nowMs
    ) {
        double[] feat = sanitize(cand.features());
        CategoryProfile prof = profiles.get(cand.type());

        double matchSim = computePositiveSimilarity(cand.type(), prof, feat);
        double rejectedSim = computeMaxRejectedSimilarity(cand.type(), prof, feat);
        double matchPct = clamp(matchSim * 100.0, 0.0, 100.0);

        double finalConf = cand.baseConfidence();
        if (useLearning) {
            if (prof.positiveCount > 0) {
                double ramp = Math.min(1.0, prof.positiveCount / 5.0);
                double adj = (matchSim - 0.48) * 32.0 * ramp;
                finalConf += clamp(adj, -8.0, 16.0);
            } else {
                finalConf += clamp((matchSim - 0.55) * 14.0, -4.0, 7.0);
            }
            if (rejectedSim >= 0.88) {
                finalConf -= 22.0;
            }
        }
        finalConf = clamp(finalConf, 0.0, 100.0);

        StoredFind existing = findMergeTarget(cand);
        if (existing != null && existing.status() == FindStatus.REJECTED) {
            return new EvalOutcome(existing, false, false, false, matchPct, 0.0);
        }

        if (finalConf < minAlertConf && existing == null) {
            return new EvalOutcome(null, false, false, false, matchPct, finalConf);
        }

        boolean isNew = existing == null;
        double prevConf = existing != null ? existing.confidence() : 0.0;
        boolean alreadyLearned = existing != null && existing.learned();
        boolean learnedNow = false;

        if (autoLearn && !alreadyLearned && finalConf >= autoLearnMinConf && rejectedSim < 0.80) {
            applyPositiveUpdate(prof, feat, AUTO_LEARN_LR);
            learnedNow = true;
        }

        StoredFind stored;
        if (isNew) {
            evictIfNeeded();
            stored = new StoredFind(
                    UUID.randomUUID().toString().substring(0, 8),
                    cand.dimension(),
                    cand.type(),
                    FindStatus.AUTO,
                    finalConf,
                    matchPct,
                    cand.minX(), cand.minY(), cand.minZ(),
                    cand.maxX(), cand.maxY(), cand.maxZ(),
                    cand.summary(),
                    feat,
                    learnedNow,
                    nowMs,
                    nowMs
            );
        } else {
            boolean upgrade = finalConf >= existing.confidence() - 1.5;
            stored = new StoredFind(
                    existing.id(),
                    existing.dimension(),
                    existing.type(),
                    existing.status(),
                    Math.max(existing.confidence(), finalConf),
                    Math.max(existing.matchPct(), matchPct),
                    Math.min(existing.minX(), cand.minX()),
                    Math.min(existing.minY(), cand.minY()),
                    Math.min(existing.minZ(), cand.minZ()),
                    Math.max(existing.maxX(), cand.maxX()),
                    Math.max(existing.maxY(), cand.maxY()),
                    Math.max(existing.maxZ(), cand.maxZ()),
                    upgrade ? cand.summary() : existing.summary(),
                    upgrade ? feat : existing.features(),
                    existing.learned() || learnedNow,
                    existing.firstSeenMs(),
                    nowMs
            );
        }

        finds.put(stored.id(), stored);
        dirty = true;

        boolean significantUpgrade = !isNew && (finalConf - prevConf) >= 12.0;
        boolean shouldAlert = finalConf >= minAlertConf && (isNew || significantUpgrade);
        return new EvalOutcome(stored, shouldAlert, isNew, learnedNow, matchPct, finalConf);
    }

    public synchronized StoredFind confirmNearest(String dimension, double x, double y, double z, double maxDist, long nowMs) {
        StoredFind target = nearest(dimension, x, y, z, maxDist);
        if (target == null) return null;

        CategoryProfile prof = profiles.get(target.type());
        applyPositiveUpdate(prof, target.features(), CONFIRM_LEARN_LR);

        StoredFind updated = new StoredFind(
                target.id(), target.dimension(), target.type(), FindStatus.CONFIRMED,
                Math.max(target.confidence(), 85.0), target.matchPct(),
                target.minX(), target.minY(), target.minZ(),
                target.maxX(), target.maxY(), target.maxZ(),
                target.summary(), target.features(), true, target.firstSeenMs(), nowMs
        );
        finds.put(updated.id(), updated);
        dirty = true;
        save();
        return updated;
    }

    public synchronized StoredFind rejectNearest(String dimension, double x, double y, double z, double maxDist, long nowMs) {
        StoredFind target = nearest(dimension, x, y, z, maxDist);
        if (target == null) return null;

        CategoryProfile prof = profiles.get(target.type());
        applyNegativeUpdate(prof, target.features());

        StoredFind updated = new StoredFind(
                target.id(), target.dimension(), target.type(), FindStatus.REJECTED,
                0.0, target.matchPct(),
                target.minX(), target.minY(), target.minZ(),
                target.maxX(), target.maxY(), target.maxZ(),
                target.summary(), target.features(), true, target.firstSeenMs(), nowMs
        );
        finds.put(updated.id(), updated);
        dirty = true;
        save();
        return updated;
    }

    public synchronized void saveIfDirty() {
        if (dirty) save();
    }

    public synchronized void save() {
        try {
            Files.createDirectories(file.getParent());
            JsonObject root = new JsonObject();

            JsonObject profObj = new JsonObject();
            for (Map.Entry<BaseType, CategoryProfile> entry : profiles.entrySet()) {
                CategoryProfile p = entry.getValue();
                JsonObject po = new JsonObject();
                po.add("centroid", toJsonArray(p.centroid));
                po.add("weights", toJsonArray(p.weights));
                po.addProperty("positiveCount", p.positiveCount);
                po.addProperty("negativeCount", p.negativeCount);
                profObj.add(entry.getKey().name(), po);
            }
            root.add("profiles", profObj);

            JsonArray findsArr = new JsonArray();
            for (StoredFind f : finds.values()) {
                JsonObject fo = new JsonObject();
                fo.addProperty("id", f.id());
                fo.addProperty("dimension", f.dimension());
                fo.addProperty("type", f.type().name());
                fo.addProperty("status", f.status().name());
                fo.addProperty("confidence", f.confidence());
                fo.addProperty("matchPct", f.matchPct());
                fo.addProperty("minX", f.minX());
                fo.addProperty("minY", f.minY());
                fo.addProperty("minZ", f.minZ());
                fo.addProperty("maxX", f.maxX());
                fo.addProperty("maxY", f.maxY());
                fo.addProperty("maxZ", f.maxZ());
                fo.addProperty("summary", f.summary());
                fo.add("features", toJsonArray(f.features()));
                fo.addProperty("learned", f.learned());
                fo.addProperty("firstSeenMs", f.firstSeenMs());
                fo.addProperty("lastSeenMs", f.lastSeenMs());
                findsArr.add(fo);
            }
            root.add("finds", findsArr);

            Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
            Files.writeString(tmp, GSON.toJson(root), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            dirty = false;
        } catch (IOException ignored) {
            // Keep dirty flag so the next save retries cleanly.
        }
    }

    private void load() {
        if (!Files.exists(file)) return;
        try {
            JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) return;
            JsonObject root = parsed.getAsJsonObject();

            if (root.has("profiles") && root.get("profiles").isJsonObject()) {
                JsonObject profObj = root.getAsJsonObject("profiles");
                for (BaseType t : BaseType.values()) {
                    if (!profObj.has(t.name())) continue;
                    JsonObject po = profObj.getAsJsonObject(t.name());
                    double[] c = fromJsonArray(po.getAsJsonArray("centroid"), profiles.get(t).centroid);
                    double[] w = fromJsonArray(po.getAsJsonArray("weights"), profiles.get(t).weights);
                    for (int i = 0; i < w.length; i++) w[i] = clamp(w[i], MIN_WEIGHT, MAX_WEIGHT);
                    int pos = po.has("positiveCount") ? po.get("positiveCount").getAsInt() : 0;
                    int neg = po.has("negativeCount") ? po.get("negativeCount").getAsInt() : 0;
                    profiles.put(t, new CategoryProfile(c, w, pos, neg));
                }
            }

            if (root.has("finds") && root.get("finds").isJsonArray()) {
                for (JsonElement el : root.getAsJsonArray("finds")) {
                    if (!el.isJsonObject()) continue;
                    JsonObject fo = el.getAsJsonObject();
                    BaseType type = BaseType.valueOf(fo.get("type").getAsString());
                    FindStatus status = FindStatus.valueOf(fo.get("status").getAsString());
                    double[] feat = fromJsonArray(fo.getAsJsonArray("features"), new double[FEATURE_COUNT]);
                    StoredFind sf = new StoredFind(
                            fo.get("id").getAsString(),
                            fo.get("dimension").getAsString(),
                            type,
                            status,
                            fo.get("confidence").getAsDouble(),
                            fo.has("matchPct") ? fo.get("matchPct").getAsDouble() : 0.0,
                            fo.get("minX").getAsInt(),
                            fo.get("minY").getAsInt(),
                            fo.get("minZ").getAsInt(),
                            fo.get("maxX").getAsInt(),
                            fo.get("maxY").getAsInt(),
                            fo.get("maxZ").getAsInt(),
                            fo.get("summary").getAsString(),
                            feat,
                            fo.has("learned") && fo.get("learned").getAsBoolean(),
                            fo.get("firstSeenMs").getAsLong(),
                            fo.get("lastSeenMs").getAsLong()
                    );
                    finds.put(sf.id(), sf);
                }
            }
        } catch (Exception ignored) {
            // Corrupt/outdated file: keep clean defaults without crashing startup.
        }
    }

    private void applyPositiveUpdate(CategoryProfile prof, double[] feat, double lr) {
        for (int i = 0; i < FEATURE_COUNT; i++) {
            double oldC = prof.centroid[i];
            prof.centroid[i] = clamp(oldC + lr * (feat[i] - oldC), 0.0, 1.0);
            if (feat[i] >= 0.35) {
                prof.weights[i] = clamp(prof.weights[i] + lr * 0.25 * feat[i], MIN_WEIGHT, MAX_WEIGHT);
            }
        }
        prof.positiveCount++;
    }

    private void applyNegativeUpdate(CategoryProfile prof, double[] feat) {
        for (int i = 0; i < FEATURE_COUNT; i++) {
            if (feat[i] >= 0.40) {
                prof.weights[i] = clamp(prof.weights[i] - 0.08 * feat[i], MIN_WEIGHT, MAX_WEIGHT);
            }
        }
        prof.negativeCount++;
    }

    private double computePositiveSimilarity(BaseType type, CategoryProfile prof, double[] feat) {
        double centroidSim = weightedCosine(feat, prof.centroid, prof.weights);
        double bestHistory = 0.0;
        int checked = 0;

        List<StoredFind> list = new ArrayList<>(finds.values());
        for (int i = list.size() - 1; i >= 0 && checked < MAX_RECENT_SIM; i--) {
            StoredFind f = list.get(i);
            if (f.type() != type || f.status() == FindStatus.REJECTED) continue;
            if (!f.learned() && f.status() != FindStatus.CONFIRMED) continue;
            double sim = weightedCosine(feat, f.features(), prof.weights);
            if (sim > bestHistory) bestHistory = sim;
            checked++;
        }

        return checked > 0 ? (centroidSim * 0.55 + bestHistory * 0.45) : centroidSim;
    }

    private double computeMaxRejectedSimilarity(BaseType type, CategoryProfile prof, double[] feat) {
        double worst = 0.0;
        int checked = 0;
        List<StoredFind> list = new ArrayList<>(finds.values());
        for (int i = list.size() - 1; i >= 0 && checked < MAX_RECENT_SIM; i--) {
            StoredFind f = list.get(i);
            if (f.type() != type || f.status() != FindStatus.REJECTED) continue;
            double sim = weightedCosine(feat, f.features(), prof.weights);
            if (sim > worst) worst = sim;
            checked++;
        }
        return worst;
    }

    private StoredFind findMergeTarget(Candidate cand) {
        for (StoredFind f : finds.values()) {
            if (!f.dimension().equals(cand.dimension()) || f.type() != cand.type()) continue;
            if (f.minX() - MERGE_PAD <= cand.maxX() && f.maxX() + MERGE_PAD >= cand.minX()
                    && f.minY() - MERGE_PAD <= cand.maxY() && f.maxY() + MERGE_PAD >= cand.minY()
                    && f.minZ() - MERGE_PAD <= cand.maxZ() && f.maxZ() + MERGE_PAD >= cand.minZ()) {
                return f;
            }
        }
        return null;
    }

    private StoredFind nearest(String dim, double x, double y, double z, double maxDist) {
        StoredFind best = null;
        double bestDist2 = maxDist * maxDist;
        for (StoredFind f : finds.values()) {
            if (!f.dimension().equals(dim)) continue;
            double dx = f.centerX() - x;
            double dy = f.centerY() - y;
            double dz = f.centerZ() - z;
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 <= bestDist2) {
                bestDist2 = d2;
                best = f;
            }
        }
        return best;
    }

    private void evictIfNeeded() {
        while (finds.size() >= MAX_STORED_FINDS) {
            String dropId = null;
            for (StoredFind f : finds.values()) {
                if (f.status() == FindStatus.AUTO) {
                    dropId = f.id();
                    break;
                }
            }
            if (dropId == null) {
                dropId = finds.keySet().iterator().next();
            }
            finds.remove(dropId);
        }
    }

    private static double weightedCosine(double[] a, double[] b, double[] w) {
        double dot = 0.0, normA = 0.0, normB = 0.0;
        for (int i = 0; i < FEATURE_COUNT; i++) {
            double wi = w[i];
            double ai = a[i];
            double bi = b[i];
            dot += wi * ai * bi;
            normA += wi * ai * ai;
            normB += wi * bi * bi;
        }
        double denom = Math.sqrt(normA) * Math.sqrt(normB);
        return denom > 1e-6 ? clamp(dot / denom, 0.0, 1.0) : 0.0;
    }

    private static double[] sanitize(double[] in) {
        double[] out = new double[FEATURE_COUNT];
        if (in == null) return out;
        for (int i = 0; i < Math.min(FEATURE_COUNT, in.length); i++) {
            out[i] = clamp(Double.isFinite(in[i]) ? in[i] : 0.0, 0.0, 1.0);
        }
        return out;
    }

    private static JsonArray toJsonArray(double[] arr) {
        JsonArray ja = new JsonArray();
        for (double v : arr) ja.add(Math.round(v * 10000.0) / 10000.0);
        return ja;
    }

    private static double[] fromJsonArray(JsonArray arr, double[] fallback) {
        double[] out = Arrays.copyOf(fallback, FEATURE_COUNT);
        if (arr == null) return out;
        for (int i = 0; i < Math.min(FEATURE_COUNT, arr.size()); i++) {
            out[i] = clamp(arr.get(i).getAsDouble(), 0.0, 1.0);
        }
        return out;
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
