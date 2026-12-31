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
 * Adaptive online-learning memory and persistent JSON store for DeepScan (v2).
 * Merges overlapping detections across ALL base types so a single large farm
 * never splits into overlapping STASH / GAMBLE boxes.
 */
public final class DeepScanBrain {
    public static final int SCHEMA_VERSION = 2;
    public static final int FEATURE_COUNT = 12;

    // Feature indices (v2)
    public static final int F_DOUBLE_CHEST = 0;
    public static final int F_SHULKER = 1;
    public static final int F_BARREL_SHELF = 2;
    public static final int F_HOPPER = 3;
    public static final int F_STORAGE_ALIGN = 4;
    public static final int F_FARM_PLANT = 5;
    public static final int F_FARM_AUTO = 6;
    public static final int F_FARM_ALIGN = 7;
    public static final int F_DISP_DROP = 8;
    public static final int F_CONTROLS = 9;
    public static final int F_REDSTONE = 10;
    public static final int F_DEPTH = 11;

    private static final double MIN_WEIGHT = 0.30;
    private static final double MAX_WEIGHT = 2.50;
    private static final double AUTO_LEARN_LR = 0.08;
    private static final double CONFIRM_LEARN_LR = 0.25;
    private static final int MERGE_PAD_XZ = 24;
    private static final int MERGE_PAD_Y = 16;
    private static final int MAX_STORED_FINDS = 160;
    private static final int MAX_RECENT_SIM = 40;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public enum BaseType {
        STASH("STASH", 0xF59E0B, 0xFDE68A),
        FARM("FARM", 0x10B981, 0x6EE7B7),
        GAMBLE("GAMBLE", 0xEC4899, 0xF9A8D4);

        private final String label;
        private final int rgb;
        private final int accentRgb;

        BaseType(String label, int rgb, int accentRgb) {
            this.label = label;
            this.rgb = rgb;
            this.accentRgb = accentRgb;
        }

        public String label() {
            return label;
        }

        public int rgb() {
            return rgb;
        }

        public int accentRgb() {
            return accentRgb;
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
            String archetype,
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
            String archetype,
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
            return (minX + maxX + 1.0) * 0.5;
        }

        public double centerY() {
            return (minY + maxY + 1.0) * 0.5;
        }

        public double centerZ() {
            return (minZ + maxZ + 1.0) * 0.5;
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
                new double[]{0.60, 0.45, 0.45, 0.35, 0.72, 0.02, 0.05, 0.02, 0.05, 0.05, 0.10, 0.68},
                new double[]{1.30, 1.60, 1.05, 1.00, 1.30, 0.30, 0.30, 0.30, 0.35, 0.35, 0.45, 0.85},
                0, 0
        ));
        profiles.put(BaseType.FARM, new CategoryProfile(
                new double[]{0.18, 0.04, 0.10, 0.52, 0.25, 0.65, 0.68, 0.72, 0.14, 0.04, 0.48, 0.66},
                new double[]{0.50, 0.30, 0.40, 1.05, 0.50, 1.45, 1.45, 1.25, 0.50, 0.30, 1.00, 0.80},
                0, 0
        ));
        profiles.put(BaseType.GAMBLE, new CategoryProfile(
                new double[]{0.08, 0.04, 0.06, 0.20, 0.12, 0.01, 0.03, 0.01, 0.62, 0.72, 0.62, 0.62},
                new double[]{0.35, 0.30, 0.35, 0.65, 0.40, 0.25, 0.25, 0.25, 1.50, 1.55, 1.25, 0.75},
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
                double adj = (matchSim - 0.48) * 28.0 * ramp;
                finalConf += clamp(adj, -8.0, 14.0);
            } else {
                finalConf += clamp((matchSim - 0.55) * 12.0, -4.0, 6.0);
            }
            if (rejectedSim >= 0.88) {
                finalConf -= 24.0;
            }
        }
        finalConf = clamp(finalConf, 0.0, 100.0);

        StoredFind existing = findMergeTargetAnyType(cand);
        if (existing != null && existing.status() == FindStatus.REJECTED) {
            return new EvalOutcome(existing, false, false, false, matchPct, 0.0);
        }

        if (finalConf < minAlertConf && existing == null) {
            return new EvalOutcome(null, false, false, false, matchPct, finalConf);
        }

        boolean isNew = existing == null;
        double prevConf = existing != null ? existing.confidence() : 0.0;
        BaseType prevType = existing != null ? existing.type() : null;
        boolean alreadyLearned = existing != null && existing.learned();
        boolean learnedNow = false;

        StoredFind stored;
        if (isNew) {
            if (autoLearn && finalConf >= autoLearnMinConf && rejectedSim < 0.80) {
                applyPositiveUpdate(prof, feat, AUTO_LEARN_LR);
                learnedNow = true;
            }
            evictIfNeeded();
            stored = new StoredFind(
                    UUID.randomUUID().toString().substring(0, 8),
                    cand.dimension(),
                    cand.type(),
                    cand.archetype(),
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
            BaseType winner = resolveWinner(
                    existing.type(), existing.status(), existing.confidence(), existing.features(),
                    cand.type(), finalConf, feat
            );
            boolean takeCand = (winner == cand.type())
                    && (existing.type() != cand.type() || finalConf >= existing.confidence() - 1.5);

            if (autoLearn && !alreadyLearned && takeCand && finalConf >= autoLearnMinConf && rejectedSim < 0.80) {
                applyPositiveUpdate(profiles.get(winner), feat, AUTO_LEARN_LR);
                learnedNow = true;
            }

            stored = new StoredFind(
                    existing.id(),
                    existing.dimension(),
                    winner,
                    existing.status(),
                    takeCand ? Math.max(finalConf, existing.type() == winner ? existing.confidence() : finalConf) : existing.confidence(),
                    takeCand ? matchPct : existing.matchPct(),
                    Math.min(existing.minX(), cand.minX()),
                    Math.min(existing.minY(), cand.minY()),
                    Math.min(existing.minZ(), cand.minZ()),
                    Math.max(existing.maxX(), cand.maxX()),
                    Math.max(existing.maxY(), cand.maxY()),
                    Math.max(existing.maxZ(), cand.maxZ()),
                    takeCand ? cand.summary() : existing.summary(),
                    takeCand ? feat : existing.features(),
                    existing.learned() || learnedNow,
                    existing.firstSeenMs(),
                    nowMs
            );
            if (takeCand) {
                stored = withArchetype(stored, cand.archetype());
            }
        }

        finds.put(stored.id(), stored);
        stored = consolidateOverlaps(stored.id());
        dirty = true;

        boolean reclassified = !isNew && prevType != stored.type();
        boolean significantUpgrade = !isNew && (stored.confidence() - prevConf) >= 14.0;
        boolean shouldAlert = stored.confidence() >= minAlertConf && (isNew || reclassified || significantUpgrade);
        return new EvalOutcome(stored, shouldAlert, isNew, learnedNow, stored.matchPct(), stored.confidence());
    }

    public synchronized StoredFind confirmNearest(String dimension, double x, double y, double z, double maxDist, long nowMs) {
        StoredFind target = nearest(dimension, x, y, z, maxDist);
        if (target == null) return null;

        CategoryProfile prof = profiles.get(target.type());
        applyPositiveUpdate(prof, target.features(), CONFIRM_LEARN_LR);

        StoredFind updated = new StoredFind(
                target.id(), target.dimension(), target.type(), target.archetype(), FindStatus.CONFIRMED,
                Math.max(target.confidence(), 88.0), target.matchPct(),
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
                target.id(), target.dimension(), target.type(), target.archetype(), FindStatus.REJECTED,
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
            root.addProperty("version", SCHEMA_VERSION);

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
                fo.addProperty("archetype", f.archetype());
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
            // Retry on next periodic save.
        }
    }

    private void load() {
        if (!Files.exists(file)) return;
        try {
            JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) return;
            JsonObject root = parsed.getAsJsonObject();

            // Automatically discard poisoned v1 finds/profiles (where farms learned as STASH/GAMBLE).
            int ver = root.has("version") ? root.get("version").getAsInt() : 1;
            if (ver < SCHEMA_VERSION) {
                dirty = true;
                return;
            }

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
                    String archetype = fo.has("archetype") ? fo.get("archetype").getAsString() : type.label();
                    StoredFind sf = new StoredFind(
                            fo.get("id").getAsString(),
                            fo.get("dimension").getAsString(),
                            type,
                            archetype,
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
            // Keep clean v2 defaults on parse error.
        }
    }

    /**
     * Decides which BaseType owns a shared spatial cluster.
     * Prevents farms' collection chests or redstone from flipping back to STASH/GAMBLE.
     */
    private static BaseType resolveWinner(
            BaseType exType, FindStatus exStatus, double exConf, double[] exFeat,
            BaseType caType, double caConf, double[] caFeat
    ) {
        if (exStatus == FindStatus.CONFIRMED) return exType;
        if (exType == caType) return exType;

        if (caType == BaseType.FARM && (exType == BaseType.STASH || exType == BaseType.GAMBLE)) {
            boolean massiveVault = exType == BaseType.STASH && exFeat[F_SHULKER] >= 0.50 && caFeat[F_FARM_PLANT] < 0.25;
            if (!massiveVault && caConf >= 58.0) return BaseType.FARM;
        }
        if (exType == BaseType.FARM && (caType == BaseType.STASH || caType == BaseType.GAMBLE)) {
            boolean massiveVault = caType == BaseType.STASH && caFeat[F_SHULKER] >= 0.50 && exFeat[F_FARM_PLANT] < 0.25;
            if (!massiveVault) return BaseType.FARM;
        }
        return caConf >= exConf + 6.0 ? caType : exType;
    }

    /** Merges any overlapping non-rejected boxes of the same dimension into one clean box. */
    private StoredFind consolidateOverlaps(String anchorId) {
        StoredFind anchor = finds.get(anchorId);
        if (anchor == null || anchor.status() == FindStatus.REJECTED) return anchor;

        boolean merged = true;
        int passes = 0;
        while (merged && passes++ < 12) {
            merged = false;
            List<StoredFind> snapshot = new ArrayList<>(finds.values());
            for (StoredFind other : snapshot) {
                if (other.id().equals(anchor.id()) || other.status() == FindStatus.REJECTED) continue;
                if (!other.dimension().equals(anchor.dimension())) continue;
                if (!boxesNear(anchor.minX(), anchor.minY(), anchor.minZ(), anchor.maxX(), anchor.maxY(), anchor.maxZ(),
                        other.minX(), other.minY(), other.minZ(), other.maxX(), other.maxY(), other.maxZ())) {
                    continue;
                }

                BaseType winner = resolveWinner(
                        anchor.type(), anchor.status(), anchor.confidence(), anchor.features(),
                        other.type(), other.confidence(), other.features()
                );
                boolean takeOther = (winner == other.type())
                        && (anchor.type() != other.type() || other.confidence() > anchor.confidence());

                anchor = new StoredFind(
                        anchor.id(),
                        anchor.dimension(),
                        winner,
                        takeOther ? other.archetype() : anchor.archetype(),
                        (anchor.status() == FindStatus.CONFIRMED || other.status() == FindStatus.CONFIRMED)
                                ? FindStatus.CONFIRMED : FindStatus.AUTO,
                        takeOther ? other.confidence() : anchor.confidence(),
                        takeOther ? other.matchPct() : anchor.matchPct(),
                        Math.min(anchor.minX(), other.minX()),
                        Math.min(anchor.minY(), other.minY()),
                        Math.min(anchor.minZ(), other.minZ()),
                        Math.max(anchor.maxX(), other.maxX()),
                        Math.max(anchor.maxY(), other.maxY()),
                        Math.max(anchor.maxZ(), other.maxZ()),
                        takeOther ? other.summary() : anchor.summary(),
                        takeOther ? other.features() : anchor.features(),
                        anchor.learned() || other.learned(),
                        Math.min(anchor.firstSeenMs(), other.firstSeenMs()),
                        Math.max(anchor.lastSeenMs(), other.lastSeenMs())
                );
                finds.remove(other.id());
                finds.put(anchor.id(), anchor);
                merged = true;
            }
        }
        return anchor;
    }

    private StoredFind findMergeTargetAnyType(Candidate cand) {
        StoredFind best = null;
        double bestOverlap = -1.0;
        for (StoredFind f : finds.values()) {
            if (!f.dimension().equals(cand.dimension())) continue;
            if (!boxesNear(f.minX(), f.minY(), f.minZ(), f.maxX(), f.maxY(), f.maxZ(),
                    cand.minX(), cand.minY(), cand.minZ(), cand.maxX(), cand.maxY(), cand.maxZ())) {
                continue;
            }
            int ox = Math.max(0, Math.min(f.maxX(), cand.maxX()) - Math.max(f.minX(), cand.minX()));
            int oz = Math.max(0, Math.min(f.maxZ(), cand.maxZ()) - Math.max(f.minZ(), cand.minZ()));
            double score = (double) ox * oz + (f.type() == cand.type() ? 1.0 : 0.0);
            if (score > bestOverlap) {
                bestOverlap = score;
                best = f;
            }
        }
        return best;
    }

    private static boolean boxesNear(
            int ax0, int ay0, int az0, int ax1, int ay1, int az1,
            int bx0, int by0, int bz0, int bx1, int by1, int bz1
    ) {
        return ax0 - MERGE_PAD_XZ <= bx1 && ax1 + MERGE_PAD_XZ >= bx0
                && ay0 - MERGE_PAD_Y <= by1 && ay1 + MERGE_PAD_Y >= by0
                && az0 - MERGE_PAD_XZ <= bz1 && az1 + MERGE_PAD_XZ >= bz0;
    }

    private static StoredFind withArchetype(StoredFind f, String archetype) {
        return new StoredFind(
                f.id(), f.dimension(), f.type(), archetype, f.status(),
                f.confidence(), f.matchPct(),
                f.minX(), f.minY(), f.minZ(), f.maxX(), f.maxY(), f.maxZ(),
                f.summary(), f.features(), f.learned(), f.firstSeenMs(), f.lastSeenMs()
        );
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
