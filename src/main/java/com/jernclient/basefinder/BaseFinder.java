package com.jernclient.basefinder;

import com.jernclient.JernClient;
import com.jernclient.core.ModuleManager;
import com.jernclient.module.BaseFinderModule;
import com.jernclient.notify.NotificationManager;
import com.jernclient.render.Gate;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.WorldChunk;

import java.util.*;

/**
 * Base Finder engine.
 *
 * Analyses only chunk data the server has already sent to this client (blocks, block states and
 * visible entities). It does not bypass anti-xray, hidden block entities or any other
 * server-side protection, and it sends no extra packets.
 */
public final class BaseFinder {
    private static final float NODE_MIN = 2.5f;

    private static final Map<String, DimData> DIMS = new HashMap<>();
    private static final PriorityQueue<ChunkJob> QUEUE =
            new PriorityQueue<>((a, b) -> Double.compare(a.priority, b.priority));
    private static final List<int[]> ALERTED = new ArrayList<>();
    private static final List<String> ALERT_DIMS = new ArrayList<>();

    private static boolean sessionActive;
    private static String serverKey = "unknown";
    private static List<Finding> saved = new ArrayList<>();
    private static DimData current;
    private static String currentDimKey = "";
    private static long tickCount;
    private static boolean wasRunning;

    static long scannedTotal;

    private BaseFinder() {}

    // ------------------------------------------------------------------ helpers

    public static long key(int cx, int cz) {
        return ((long) cx & 0xFFFFFFFFL) | (((long) cz & 0xFFFFFFFFL) << 32);
    }

    private static BaseFinderModule module() { return ModuleManager.get(BaseFinderModule.class); }

    public static boolean running() {
        BaseFinderModule m = module();
        return m != null && m.enabled() && sessionActive && Gate.ok(MinecraftClient.getInstance());
    }

    public static String compass(double dx, double dz) {
        double ang = Math.toDegrees(Math.atan2(dx, -dz));
        if (ang < 0) ang += 360;
        String[] n = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        return n[(int) Math.round(ang / 45.0) % 8];
    }

    public static String fmtDist(double d) {
        return d < 1000 ? (int) d + "m" : String.format(Locale.ROOT, "%.1fkm", d / 1000.0);
    }

    // ------------------------------------------------------------------ lifecycle

    public static void onModuleEnabled() {
        BlockCatalog.init();
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc != null && mc.world != null && sessionActive) scanLoaded(mc);
    }

    public static void onModuleDisabled() {
        QUEUE.clear();
        for (DimData d : DIMS.values()) d.pending.clear();
    }

    public static void shutdown() {
        if (sessionActive) persist();
    }

    private static void startSession(MinecraftClient mc) {
        sessionActive = true;
        String key = "unknown";
        try {
            if (mc.isInSingleplayer() && mc.getServer() != null) {
                key = "sp_" + mc.getServer().getSaveProperties().getLevelName();
            } else if (mc.getCurrentServerEntry() != null) {
                key = mc.getCurrentServerEntry().address;
            }
        } catch (RuntimeException e) {
            key = "unknown";
        }
        serverKey = key;
        saved = BaseDatabase.load(serverKey);
    }

    private static void endSession() {
        persist();
        sessionActive = false;
        DIMS.clear();
        QUEUE.clear();
        ALERTED.clear();
        ALERT_DIMS.clear();
        saved = new ArrayList<>();
        current = null;
        currentDimKey = "";
        scannedTotal = 0;
    }

    private static void persist() {
        if (!saved.isEmpty()) BaseDatabase.save(serverKey, saved);
    }

    // ------------------------------------------------------------------ chunk intake

    public static void onChunkLoad(ClientWorld world, WorldChunk chunk) {
        BaseFinderModule m = module();
        if (m == null || !m.enabled() || !sessionActive) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (!Gate.ok(mc)) return;
        DimData dd = DIMS.computeIfAbsent(Dim.keyOf(world), DimData::new);
        enqueue(mc, world, chunk, dd, m);
    }

    private static void enqueue(MinecraftClient mc, ClientWorld w, WorldChunk chunk, DimData dd, BaseFinderModule m) {
        long k = key(chunk.getPos().x, chunk.getPos().z);
        if (!dd.pending.add(k)) return;
        double prio = 0;
        if (mc.player != null) {
            double dx = chunk.getPos().x - (mc.player.getBlockX() >> 4);
            double dz = chunk.getPos().z - (mc.player.getBlockZ() >> 4);
            prio = dx * dx + dz * dz;
        }
        int bottom = w.getBottomY();
        int yMin, yMax;
        switch (dd.dim) {
            case NETHER -> { yMin = bottom + 1; yMax = 124; }
            case END -> { yMin = bottom; yMax = 100; }
            default -> { yMin = bottom; yMax = 72; }
        }
        QUEUE.add(new ChunkJob(dd, dd.dim, chunk, prio, m.tunnels(), yMin, yMax));
    }

    private static void scanLoaded(MinecraftClient mc) {
        BaseFinderModule m = module();
        ClientWorld w = mc.world;
        if (m == null || w == null || mc.player == null) return;
        DimData dd = DIMS.computeIfAbsent(Dim.keyOf(w), DimData::new);
        int vd = mc.options.getClampedViewDistance() + 1;
        int pcx = mc.player.getBlockX() >> 4, pcz = mc.player.getBlockZ() >> 4;
        for (int dx = -vd; dx <= vd; dx++) {
            for (int dz = -vd; dz <= vd; dz++) {
                WorldChunk c = w.getChunkManager().getWorldChunk(pcx + dx, pcz + dz);
                if (c == null) continue;
                if (dd.results.containsKey(key(pcx + dx, pcz + dz))) continue;
                enqueue(mc, w, c, dd, m);
            }
        }
    }

    // ------------------------------------------------------------------ tick

    public static void tick(MinecraftClient mc) {
        ClientWorld w = mc.world;
        if (w == null) {
            if (sessionActive) endSession();
            return;
        }
        if (!sessionActive) startSession(mc);
        BaseFinderModule m = module();
        if (m == null || !m.enabled() || !Gate.ok(mc)) {
            wasRunning = false;
            return;
        }
        String dk = Dim.keyOf(w);
        if (!dk.equals(currentDimKey) || current == null || !wasRunning) {
            currentDimKey = dk;
            current = DIMS.computeIfAbsent(dk, DimData::new);
            wasRunning = true;
            scanLoaded(mc);
        }
        tickCount++;

        long deadline = System.nanoTime() + (long) (m.budgetMs() * 1_000_000.0);
        while (!QUEUE.isEmpty()) {
            ChunkJob job = QUEUE.peek();
            if (job.step(deadline)) QUEUE.poll();
            if (System.nanoTime() >= deadline) break;
        }

        if (m.entities() && tickCount % 20 == 0) scanEntities(w, current);

        if (tickCount % 40 == 0) {
            for (DimData dd : DIMS.values()) {
                if (dd.dirty || dd.tunnels.consumeDirty()) rebuild(mc, dd, m);
            }
        }
    }

    // ------------------------------------------------------------------ entities

    private static float entityWeight(EntityType<?> t) {
        if (t == EntityType.ITEM_FRAME || t == EntityType.GLOW_ITEM_FRAME) return 1.5f;
        if (t == EntityType.ARMOR_STAND) return 2.0f;
        if (t == EntityType.PAINTING) return 0.8f;
        if (t == EntityType.HOPPER_MINECART) return 4.0f;
        if (t == EntityType.CHEST_MINECART) return 0.5f;
        return 0f;
    }

    private static void scanEntities(ClientWorld w, DimData dd) {
        Map<Long, Float> sums = new HashMap<>();
        for (Entity e : w.getEntities()) {
            float v = entityWeight(e.getType());
            if (v <= 0f) continue;
            sums.merge(key(e.getBlockX() >> 4, e.getBlockZ() >> 4), v, Float::sum);
        }
        for (Map.Entry<Long, Float> en : sums.entrySet()) {
            Float old = dd.entityEvidence.get(en.getKey());
            if (old == null || en.getValue() > old) {
                dd.entityEvidence.put(en.getKey(), en.getValue());
                dd.dirty = true;
            }
        }
    }

    // ------------------------------------------------------------------ scoring and clustering

    private static float soft(float x, float cap) {
        return cap * (1f - (float) Math.exp(-Math.max(0f, x) / cap));
    }

    private static void rescore(DimData dd, BaseFinderModule m) {
        if (dd.tunnels != null) {
            dd.tunnelSegs = dd.tunnels.qualified(m.tunnelMinLength(), Math.max(8, m.tunnelMinLength() / 2));
            dd.tunnelEvidence = m.tunnels() ? TunnelTracker.chunkEvidence(dd.tunnelSegs) : new HashMap<>();
        }
        boolean filter = m.naturalFilter();
        for (ChunkResult r : dd.results.values()) {
            long k = key(r.cx, r.cz);
            float[] field = filter ? dd.sigField.get(k) : null;
            Float ent = dd.entityEvidence.get(k);
            r.entity = ent == null ? 0f : ent;
            Float tun = dd.tunnelEvidence.get(k);
            r.tunnel = tun == null ? 0f : tun;

            float total = 0f, discSum = 0f;
            int cats = 0, discN = 0;
            for (Cat c : Cat.values()) {
                int i = c.ordinal();
                float raw = c == Cat.TUNNEL ? r.tunnel : (c == Cat.ACTIVITY ? r.raw[i] + r.entity : r.raw[i]);
                float disc = 0f;
                if (field != null) {
                    for (Signature s : Signature.values()) disc = Math.max(disc, field[s.ordinal()] * s.disc[i]);
                }
                float v = soft(raw * (1f - disc), c.cap);
                r.adj[i] = v;
                total += v;
                if (v >= 2f) cats++;
                if (raw > 0.5f) { discSum += disc; discN++; }
            }
            total *= 1f + Math.min(0.5f, 0.12f * Math.max(0, cats - 1));
            r.discount = discN == 0 ? 0f : discSum / discN;
            r.score = total;
        }
    }

    private static void rebuild(MinecraftClient mc, DimData dd, BaseFinderModule m) {
        dd.dirty = false;
        rescore(dd, m);
        dd.findings = clusters(dd, m.minScore());
        if (dd == current) alerts(mc, dd, m);
    }

    private static List<Finding> clusters(DimData dd, float minScore) {
        List<Finding> out = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (ChunkResult start : dd.results.values()) {
            if (start.score < NODE_MIN) continue;
            if (!seen.add(key(start.cx, start.cz))) continue;

            ArrayDeque<ChunkResult> q = new ArrayDeque<>();
            q.add(start);
            float sum = 0, wx = 0, wz = 0, disc = 0;
            float[] cats = new float[Cat.N];
            int n = 0;
            ChunkResult top = start;
            int minCX = start.cx, maxCX = start.cx, minCZ = start.cz, maxCZ = start.cz;
            while (!q.isEmpty()) {
                ChunkResult r = q.poll();
                n++;
                sum += r.score;
                wx += r.score * (r.cx * 16 + 8);
                wz += r.score * (r.cz * 16 + 8);
                disc += r.discount * r.score;
                for (int i = 0; i < Cat.N; i++) cats[i] += r.adj[i];
                if (r.score > top.score) top = r;
                minCX = Math.min(minCX, r.cx); maxCX = Math.max(maxCX, r.cx);
                minCZ = Math.min(minCZ, r.cz); maxCZ = Math.max(maxCZ, r.cz);
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        if (dx == 0 && dz == 0) continue;
                        ChunkResult o = dd.results.get(key(r.cx + dx, r.cz + dz));
                        if (o != null && o.score >= NODE_MIN && seen.add(key(o.cx, o.cz))) q.add(o);
                    }
                }
            }
            if (sum < minScore) continue;

            Finding f = new Finding();
            f.dimKey = dd.key;
            f.score = sum;
            f.chunks = n;
            f.cx = Math.round(wx / sum);
            f.cz = Math.round(wz / sum);
            f.minX = minCX * 16; f.maxX = maxCX * 16 + 15;
            f.minZ = minCZ * 16; f.maxZ = maxCZ * 16 + 15;
            f.discount = disc / sum;
            System.arraycopy(cats, 0, f.cats, 0, Cat.N);
            if (top.bestW > 0f) {
                BlockPos hp = BlockPos.fromLong(top.bestPos);
                f.x = hp.getX(); f.y = hp.getY(); f.z = hp.getZ();
            } else {
                f.x = top.cx * 16 + 8; f.z = top.cz * 16 + 8; f.y = 64;
            }
            f.confidence = (float) Math.max(0.05, Math.min(0.99,
                    (1.0 - Math.exp(-sum / 40.0)) * (1.0 - 0.6 * f.discount)));
            f.type = classify(f);
            f.time = System.currentTimeMillis();
            out.add(f);
        }
        return out;
    }

    private static String classify(Finding f) {
        float tot = 0;
        for (float v : f.cats) tot += v;
        if (tot <= 0) return "Possible base";
        float sto = f.cats[Cat.STORAGE.ordinal()];
        float bld = f.cats[Cat.BUILD.ordinal()];
        float red = f.cats[Cat.REDSTONE.ordinal()] + f.cats[Cat.FARM.ordinal()];
        float tun = f.cats[Cat.TUNNEL.ordinal()];
        float act = f.cats[Cat.ACTIVITY.ordinal()];
        if (tun >= 0.6f * tot) return "Tunnel network";
        if (f.chunks <= 2 && sto >= 0.5f * tot && sto >= 10f) return "Stash";
        if (sto >= 0.4f * tot) return "Storage base";
        if (red >= 0.35f * tot) return "Redstone / farm";
        if (act >= 0.4f * tot) return "Active area";
        if (bld >= 0.4f * tot) return "Built area";
        return "Possible base";
    }

    // ------------------------------------------------------------------ alerts and saving

    private static boolean alreadyAlerted(String dim, int x, int z) {
        for (int i = 0; i < ALERTED.size(); i++) {
            if (!ALERT_DIMS.get(i).equals(dim)) continue;
            int[] a = ALERTED.get(i);
            long dx = a[0] - x, dz = a[1] - z;
            if (dx * dx + dz * dz < 160L * 160L) return true;
        }
        return false;
    }

    private static void alerts(MinecraftClient mc, DimData dd, BaseFinderModule m) {
        for (Finding f : dd.findings) {
            if (alreadyAlerted(dd.key, f.cx, f.cz)) continue;
            ALERTED.add(new int[] {f.cx, f.cz});
            ALERT_DIMS.add(dd.key);

            boolean known = false;
            for (Finding s : saved) {
                if (s.dimKey.equals(dd.key) && s.distanceTo(f.cx, f.cz) < 96) { known = true; break; }
            }
            if (m.saveBases()) saveFinding(f);
            if (known) continue; // saw this one in an earlier session: no new alert

            if (m.alerts()) {
                NotificationManager.push("Base found", f.type + " at " + f.cx + ", " + f.cz);
                if (m.chatAlerts() && mc.inGameHud != null) {
                    double d = mc.player == null ? 0 : f.distanceTo(mc.player.getX(), mc.player.getZ());
                    String dir = mc.player == null ? "" : " " + compass(f.cx - mc.player.getX(), f.cz - mc.player.getZ());
                    mc.inGameHud.getChatHud().addMessage(Text.literal("\u00a7b[JernClient]\u00a7r " + f.type
                            + " (" + Math.round(f.confidence * 100) + "%) at " + f.x + ", " + f.y + ", " + f.z
                            + " - " + fmtDist(d) + dir));
                }
            }
        }
    }

    private static void saveFinding(Finding f) {
        for (Finding s : saved) {
            if (s.dimKey.equals(f.dimKey) && s.distanceTo(f.cx, f.cz) < 96) {
                if (f.score > s.score) {
                    s.score = f.score; s.confidence = f.confidence; s.type = f.type; s.chunks = f.chunks;
                    s.x = f.x; s.y = f.y; s.z = f.z; s.cx = f.cx; s.cz = f.cz; s.time = f.time;
                    persist();
                }
                return;
            }
        }
        Finding copy = new Finding();
        copy.dimKey = f.dimKey; copy.score = f.score; copy.confidence = f.confidence; copy.type = f.type;
        copy.chunks = f.chunks; copy.x = f.x; copy.y = f.y; copy.z = f.z; copy.cx = f.cx; copy.cz = f.cz;
        copy.minX = copy.maxX = f.cx; copy.minZ = copy.maxZ = f.cz;
        copy.time = f.time; copy.saved = true;
        saved.add(copy);
        persist();
        BaseDatabase.log(serverKey, f);
    }

    public static void deleteSaved(Finding f) {
        if (saved.remove(f)) {
            BaseDatabase.save(serverKey, saved);
        } else {
            for (Iterator<Finding> it = saved.iterator(); it.hasNext(); ) {
                Finding s = it.next();
                if (s.dimKey.equals(f.dimKey) && s.distanceTo(f.cx, f.cz) < 96) it.remove();
            }
            BaseDatabase.save(serverKey, saved);
        }
        // do not alert again for the same spot this session
        if (!alreadyAlerted(f.dimKey, f.cx, f.cz)) {
            ALERTED.add(new int[] {f.cx, f.cz});
            ALERT_DIMS.add(f.dimKey);
        }
    }

    // ------------------------------------------------------------------ queries for HUD / GUI

    public static ChunkResult result(int cx, int cz) {
        return current == null ? null : current.results.get(key(cx, cz));
    }

    public static List<TunnelTracker.Seg> tunnelSegs() {
        return current == null ? List.of() : current.tunnelSegs;
    }

    /** Live findings of the current dimension plus remembered ones, sorted per the module setting. */
    public static List<Finding> findings(double px, double pz) {
        List<Finding> out = new ArrayList<>();
        if (current != null) out.addAll(current.findings);
        for (Finding s : saved) {
            if (!s.dimKey.equals(currentDimKey)) continue;
            boolean overlapped = false;
            for (Finding l : out) {
                if (l.distanceTo(s.cx, s.cz) < 96) { overlapped = true; break; }
            }
            if (!overlapped) out.add(s);
        }
        BaseFinderModule m = module();
        boolean byDistance = m != null && m.sortByDistance();
        if (byDistance) out.sort(Comparator.comparingDouble(f -> f.distanceTo(px, pz)));
        else out.sort((a, b) -> Float.compare(b.score, a.score));
        return out;
    }

    /** Number of scanned chunks (of 1024) inside one 32x32-chunk region of the current dimension. */
    public static int regionChunks(int rx, int rz) {
        if (current == null) return 0;
        Integer v = current.regionCounts.get(key(rx, rz));
        return v == null ? 0 : v;
    }

    public static int scannedChunks() { return current == null ? 0 : current.results.size(); }
    public static int queued() { return QUEUE.size(); }
    public static String dimKey() { return currentDimKey; }
}
