package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.gui.Gfx;
import com.jernclient.gui.Theme;
import com.jernclient.hud.HudModule;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.ModeSetting;
import com.jernclient.setting.NumberSetting;
import com.mojang.authlib.GameProfile;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.scoreboard.Team;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.world.GameMode;
import net.minecraft.world.World;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Tracks online staff using DonutSMP's known staff list, rank/star markers, vanish checks, and region alerts. */
public final class StaffListModule extends HudModule {
    public static final List<String> DONUT_STAFF = List.of(
            "FluffyMaster07",
            "archivePedro",
            "Munkerlich",
            "Frenk_Btw",
            "Napooo_",
            "auzzitech",
            "CryptoDaveYT",
            "W1zox_",
            "ZEEF69",
            "showered",
            "CaptainMoose35",
            "BobIsFound",
            "NoahvdAa",
            "0GSummer",
            "LzouzMP5",
            "Pastagamer08",
            "u_vv",
            "Owen1212055",
            "Splaterd",
            "Fallerfly",
            "Bloodspulse",
            "_chaon",
            "Dough4",
            "evify"
    );

    // Optional: extra lowercase usernames (e.g., newer staff not yet in DONUT_STAFF).
    private static final Set<String> CUSTOM_STAFF = Set.of();

    private static final Set<String> STAFF_KEYS = buildStaffKeys();
    private static final int[] STAR_MARKERS = {
            0x2605, 0x2606, 0x2726, 0x2727, 0x272A, 0x272F, 0x2730, 0x2B50
    };
    private static final Pattern ACCOUNT_NAME = Pattern.compile("[.*]?[A-Za-z0-9_]{1,16}");

    private static final int SCAN_INTERVAL_TICKS = 10;
    private static final int SETTLE_TICKS = 60;
    private static final int VANISH_CONFIRM_SCANS = 2;
    private static final int GROUP_THRESHOLD = 3;
    private static final int SWITCH_ECHO_TICKS = 20;
    private static final long ALERT_HIGHLIGHT_MS = 4000L;
    private static final long ALERT_COOLDOWN_MS = 120_000L;
    private static final long REGION_MARK_MS = 600_000L;
    private static final long NEARBY_GRACE_MS = 10_000L;
    private static final long WATCH_GRACE_MS = 10_000L;

    // Settings
    private final ModeSetting matchMode = add(new ModeSetting("Match mode", "Donut + Ranks", "Donut + Ranks", "Donut Only", "Ranks Only"));
    private final BoolSetting matchStars = add(new BoolSetting("Match star icons", false));
    private final BoolSetting regionAlert = add(new BoolSetting("Region alert", true));
    private final BoolSetting chatAlerts = add(new BoolSetting("Chat alerts", true));
    private final BoolSetting soundAlerts = add(new BoolSetting("Sound alerts", true));
    private final BoolSetting showRank = add(new BoolSetting("Show rank", false));
    private final BoolSetting showPing = add(new BoolSetting("Show ping", false));
    private final BoolSetting hideWhenEmpty = add(new BoolSetting("Hide if empty", false));
    private final NumberSetting maxRows = add(new NumberSetting("Max rows", 8, 1, 24, 1));

    // Colors
    private final ColorSetting alertColor = add(new ColorSetting("Near / Alert", 0xFFFF3B5C));
    private final ColorSetting regionColor = add(new ColorSetting("In Region", 0xFFA855F7));
    private final ColorSetting hiddenColor = add(new ColorSetting("Spec / Vanish", 0xFFFFB703));
    private final ColorSetting onlineColor = add(new ColorSetting("Online", 0xFF2DD4BF));

    public enum Presence {
        ONLINE,
        SPECTATOR,
        VANISHED
    }

    private record RankMatch(String rank, int seniority) {}

    private record Classified(
            String name,
            Text display,
            Team team,
            Text prefix,
            Text suffix,
            RankMatch match
    ) {
        boolean isFor(String name, Text display, Team team, Text prefix, Text suffix) {
            return this.display == display
                    && this.team == team
                    && this.prefix == prefix
                    && this.suffix == suffix
                    && this.name.equals(name);
        }
    }

    private static final class Sighting {
        long provenAt;
        long watchingSince;
        long alertedAt;
        long highlightUntil;
        boolean nearby;
        float distance;
        long bodyLostAt;
        int bodyTick;
        int switchAlertTick = -1;
        boolean switchedToSpectator;
        long untrackedSince;

        boolean marked(long now) {
            return nearby || (provenAt != 0L && (now - provenAt) < REGION_MARK_MS);
        }

        void prove(long now) {
            if (!watching(now)) {
                watchingSince = now;
            }
            provenAt = now;
        }

        boolean watching(long now) {
            return nearby || (provenAt != 0L && (now - provenAt) < WATCH_GRACE_MS);
        }

        boolean coolingDown(long now) {
            return alertedAt != 0L && (now - alertedAt) < ALERT_COOLDOWN_MS;
        }
    }

    private static final class Staff {
        final UUID id;
        String name = "";
        String rank = "STAFF";
        int seniority = 50;
        Presence presence = Presence.ONLINE;
        GameMode lastGameMode = null;
        int ping = -1;
        int offTabScans = 0;

        Staff(UUID id) {
            this.id = id;
        }

        void update(String name, RankMatch match, Presence presence, GameMode mode, int ping) {
            this.name = name;
            this.rank = match.rank;
            this.seniority = match.seniority;
            this.presence = presence;
            this.lastGameMode = mode;
            this.ping = ping;
        }
    }

    private static final class Changes {
        final List<Staff> joined = new ArrayList<>();
        final List<Staff> changed = new ArrayList<>();
        final List<Staff> left = new ArrayList<>();

        boolean isEmpty() {
            return joined.isEmpty() && changed.isEmpty() && left.isEmpty();
        }
    }

    private record HudRow(
            String name,
            String rank,
            Presence presence,
            boolean nearby,
            boolean inRegion,
            boolean watching,
            long watchingSince,
            float distance,
            int ping,
            long highlightUntil
    ) {}

    private record HudSnapshot(
            HudRow[] rows,
            int totalCount,
            int hiddenCount,
            int hudW,
            int hudH
    ) {}

    private static final HudSnapshot EMPTY_SNAP = new HudSnapshot(new HudRow[0], 0, 0, 152, 43);

    private static boolean profileMethodsLookedUp;
    private static Method profileNameMethod;
    private static Method profileIdMethod;

    private final Map<UUID, Staff> staff = new LinkedHashMap<>();
    private final Map<UUID, Classified> classified = new HashMap<>();
    private final Map<UUID, Sighting> sightings = new HashMap<>();
    private List<Staff> sorted = List.of();

    private ClientPlayNetworkHandler lastConnection = null;
    private World lastWorld = null;
    private int ticksToScan = 0;
    private int settleTicks = 0;
    private int tickCount = 0;
    private boolean primed = false;
    private boolean resort = false;
    private boolean lastRegionAlert = true;
    private int lastConfigHash = 0;

    private volatile HudSnapshot hudSnap = EMPTY_SNAP;

    public StaffListModule() {
        super("Staff List",
              "Lists online DonutSMP staff and rank matches with vanish and proximity tracking.",
              Category.VISUALS, false, "Top Left", 8, 196);
    }

    private static Set<String> buildStaffKeys() {
        Set<String> keys = new HashSet<>();
        for (String name : DONUT_STAFF) {
            keys.add(name.toLowerCase(Locale.ROOT));
        }
        for (String name : CUSTOM_STAFF) {
            keys.add(name.toLowerCase(Locale.ROOT));
        }
        return Set.copyOf(keys);
    }

    public static boolean isKnownStaff(String name) {
        return name != null && STAFF_KEYS.contains(name.toLowerCase(Locale.ROOT));
    }

    private static boolean isAccount(UUID id, String name) {
        return id != null && name != null && id.version() != 2 && ACCOUNT_NAME.matcher(name).matches();
    }

    private int configHash() {
        int h = matchMode.get().hashCode();
        h = 31 * h + (matchStars.get() ? 1 : 0);
        h = 31 * h + (showRank.get() ? 1 : 0);
        h = 31 * h + (showPing.get() ? 1 : 0);
        h = 31 * h + maxRows.intValue();
        return h;
    }

    private void forget() {
        staff.clear();
        sorted = List.of();
        classified.clear();
        forgetRegion();
        hudSnap = EMPTY_SNAP;
    }

    private void forgetRegion() {
        sightings.clear();
        resort = true;
    }

    @Override
    protected void onDisable() {
        forget();
        lastConnection = null;
        lastWorld = null;
        primed = false;
        settleTicks = 0;
        ticksToScan = 0;
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (mc == null || mc.player == null || mc.world == null) {
            if (lastConnection != null || !staff.isEmpty() || !sightings.isEmpty()) {
                forget();
            }
            lastConnection = null;
            lastWorld = null;
            primed = false;
            return;
        }

        ClientPlayNetworkHandler conn = mc.getNetworkHandler();
        if (conn == null) {
            if (lastConnection != null || !staff.isEmpty()) {
                forget();
            }
            lastConnection = null;
            primed = false;
            return;
        }

        if (conn != lastConnection) {
            lastConnection = conn;
            lastWorld = mc.world;
            forget();
            settleTicks = SETTLE_TICKS;
            ticksToScan = 0;
            primed = false;
        } else if (mc.world != lastWorld) {
            // Dimension or shard switch clears region proximity markings while keeping the staff list alive.
            lastWorld = mc.world;
            forgetRegion();
        }

        boolean regOn = regionAlert.get();
        if (!regOn && lastRegionAlert) {
            forgetRegion();
        }
        lastRegionAlert = regOn;

        int cfg = configHash();
        if (cfg != lastConfigHash) {
            lastConfigHash = cfg;
            classified.clear();
            ticksToScan = 0;
            resort = true;
        }

        if (settleTicks > 0) settleTicks--;
        tickCount++;
        long now = System.currentTimeMillis();

        if (regOn) {
            checkGameModeSwitches(mc, conn, now);
            trackBodies(mc, now);
        }

        boolean hudDirty = false;
        if (--ticksToScan <= 0) {
            ticksToScan = SCAN_INTERVAL_TICKS;
            Changes changes = scan(mc, conn, now);
            if (primed) {
                announce(mc, changes);
            } else if (settleTicks == 0) {
                primed = true;
            }
            hudDirty = true;
        }

        if (resort) {
            sortView(now);
            hudDirty = true;
        }

        if (hudDirty || (!sightings.isEmpty() && (tickCount & 3) == 0)) {
            publishHud(now);
        }
    }

    private Changes scan(MinecraftClient mc, ClientPlayNetworkHandler conn, long now) {
        UUID self = mc.player.getUuid();
        String mode = matchMode.get();
        boolean checkDonut = !"Ranks Only".equals(mode);
        boolean checkRanks = !"Donut Only".equals(mode);
        boolean checkStars = checkRanks && matchStars.get();

        Set<UUID> listed = new HashSet<>();
        for (PlayerListEntry info : conn.getListedPlayerListEntries()) {
            UUID id = profileId(info.getProfile());
            if (id != null) listed.add(id);
        }

        Changes changes = new Changes();
        Set<UUID> inTab = new HashSet<>();

        for (PlayerListEntry info : conn.getPlayerList()) {
            GameProfile profile = info.getProfile();
            UUID id = profileId(profile);
            String name = profileName(profile);
            if (id == null || id.equals(self) || !isAccount(id, name)) continue;

            boolean donutMatch = checkDonut && isKnownStaff(name);
            RankMatch rankMatch = checkRanks ? matchRankCached(info, id, name, checkStars) : null;
            if (!donutMatch && rankMatch == null) continue;

            if (rankMatch == null) {
                rankMatch = new RankMatch("STAFF", 50);
            }

            inTab.add(id);
            GameMode gm = info.getGameMode();
            Presence presence = gm == GameMode.SPECTATOR
                    ? Presence.SPECTATOR
                    : (listed.contains(id) ? Presence.ONLINE : Presence.VANISHED);

            Staff tracked = staff.get(id);
            if (tracked == null) {
                tracked = new Staff(id);
                tracked.update(name, rankMatch, presence, gm, info.getLatency());
                staff.put(id, tracked);
                changes.joined.add(tracked);
            } else {
                Presence before = tracked.presence;
                tracked.update(name, rankMatch, presence, gm, info.getLatency());
                tracked.offTabScans = 0;
                if (before != presence) {
                    changes.changed.add(tracked);
                }
            }
        }

        classified.keySet().retainAll(inTab);
        List<UUID> toRemove = new ArrayList<>();
        for (Staff tracked : staff.values()) {
            if (!inTab.contains(tracked.id)) {
                if (mc.world.getPlayerByUuid(tracked.id) != null) {
                    if (++tracked.offTabScans >= VANISH_CONFIRM_SCANS && tracked.presence != Presence.VANISHED) {
                        tracked.presence = Presence.VANISHED;
                        changes.changed.add(tracked);
                    }
                } else {
                    toRemove.add(tracked.id);
                    changes.left.add(tracked);
                }
            }
        }
        for (UUID id : toRemove) {
            staff.remove(id);
        }

        pruneSightings(now);
        sortView(now);
        return changes;
    }

    private void checkGameModeSwitches(MinecraftClient mc, ClientPlayNetworkHandler conn, long now) {
        if (staff.isEmpty()) return;
        for (Staff tracked : staff.values()) {
            PlayerListEntry info = conn.getPlayerListEntry(tracked.id);
            if (info == null) continue;
            GameMode current = info.getGameMode();
            GameMode prev = tracked.lastGameMode;
            if (current == null || prev == null || current == prev) continue;

            tracked.lastGameMode = current;
            Sighting seen = sightings.computeIfAbsent(tracked.id, k -> new Sighting());
            if (!seen.marked(now)) resort = true;
            seen.prove(now);

            if (!seen.coolingDown(now)) {
                seen.switchAlertTick = tickCount;
                seen.switchedToSpectator = (current == GameMode.SPECTATOR);
                triggerAlert(mc, seen, now, tracked.name,
                        current == GameMode.SPECTATOR ? "switched to Spectator" : "switched to " + formatMode(current));
            }
        }
    }

    private void trackBodies(MinecraftClient mc, long now) {
        if (staff.isEmpty()) return;
        PlayerEntity self = mc.player;

        for (PlayerEntity body : mc.world.getPlayers()) {
            if (body == self) continue;
            Staff tracked = staff.get(body.getUuid());
            if (tracked == null) continue;

            Sighting seen = sightings.computeIfAbsent(tracked.id, k -> new Sighting());
            seen.prove(now);
            seen.bodyTick = tickCount;
            seen.distance = self.distanceTo(body);

            if (!seen.nearby) {
                seen.nearby = true;
                resort = true;
                boolean newAppearance = seen.bodyLostAt == 0L || (now - seen.bodyLostAt) > NEARBY_GRACE_MS;
                if (newAppearance) {
                    triggerAlert(mc, seen, now, tracked.name, "spotted nearby (" + Math.round(seen.distance) + "m)");
                }
            }
        }

        for (Sighting seen : sightings.values()) {
            if (seen.nearby && seen.bodyTick != tickCount) {
                seen.nearby = false;
                seen.bodyLostAt = now;
                resort = true;
            }
        }
    }

    private void pruneSightings(long now) {
        boolean[] removed = {false};
        sightings.entrySet().removeIf(entry -> {
            Sighting seen = entry.getValue();
            if (staff.containsKey(entry.getKey())) {
                seen.untrackedSince = 0L;
                return false;
            }
            if (seen.untrackedSince == 0L) {
                seen.untrackedSince = now;
                return false;
            }
            if ((now - seen.untrackedSince) > WATCH_GRACE_MS) {
                removed[0] = true;
                return true;
            }
            return false;
        });
        if (removed[0]) resort = true;
    }

    private void sortView(long now) {
        List<Staff> view = new ArrayList<>(staff.values());
        view.sort(Comparator
                .comparingInt((Staff s) -> groupOf(s, now))
                .thenComparingInt(s -> s.seniority)
                .thenComparing(s -> s.name, String.CASE_INSENSITIVE_ORDER));
        sorted = List.copyOf(view);
        resort = false;
    }

    private int groupOf(Staff s, long now) {
        Sighting seen = sightings.get(s.id);
        if (seen != null && seen.nearby) return 0;
        if (seen != null && seen.marked(now)) return 1;
        return s.presence != Presence.ONLINE ? 2 : 3;
    }

    private void triggerAlert(MinecraftClient mc, Sighting seen, long now, String name, String detail) {
        seen.alertedAt = now;
        seen.highlightUntil = now + ALERT_HIGHLIGHT_MS;
        if (primed && chatAlerts.get() && mc.player != null) {
            MutableText msg = Text.literal("[Staff] ").formatted(Formatting.AQUA)
                    .append(Text.literal(name).formatted(Formatting.WHITE))
                    .append(Text.literal(" " + detail).formatted(Formatting.RED));
            mc.player.sendMessage(msg, false);
        }
        if (primed && soundAlerts.get() && mc.player != null) {
            mc.player.playSound(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 0.85f, 1.25f);
        }
    }

    private void announce(MinecraftClient mc, Changes changes) {
        changes.changed.removeIf(this::echoesSwitchAlert);
        if (changes.isEmpty()) return;

        if (chatAlerts.get() && mc.player != null) {
            sendGroup(mc, changes.joined, "joined", Formatting.YELLOW);
            for (Staff s : changes.changed) {
                String text = switch (s.presence) {
                    case ONLINE -> "is visible again";
                    case SPECTATOR -> "switched to Spectator";
                    case VANISHED -> s.offTabScans > 0 ? "vanished (off TAB, still nearby)" : "vanished (hidden from TAB)";
                };
                Formatting col = s.presence == Presence.ONLINE ? Formatting.GREEN : Formatting.RED;
                sendSingle(mc, s, text, col);
            }
            for (Staff s : changes.left) {
                String text = s.presence == Presence.VANISHED ? "is out of sight" : "left";
                Formatting col = s.presence == Presence.VANISHED ? Formatting.YELLOW : Formatting.GREEN;
                sendSingle(mc, s, text, col);
            }
        }

        boolean urgent = !changes.joined.isEmpty() || changes.changed.stream().anyMatch(s -> s.presence != Presence.ONLINE);
        if (urgent && soundAlerts.get() && mc.player != null) {
            mc.player.playSound(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.25f);
        }
    }

    private void sendGroup(MinecraftClient mc, List<Staff> group, String verb, Formatting color) {
        if (group.isEmpty()) return;
        if (group.size() > GROUP_THRESHOLD) {
            StringBuilder names = new StringBuilder();
            for (int i = 0; i < group.size(); i++) {
                if (i > 0) names.append(", ");
                names.append(group.get(i).name);
            }
            MutableText msg = Text.literal("[Staff] ").formatted(Formatting.AQUA)
                    .append(Text.literal(group.size() + " staff " + verb + ": ").formatted(color))
                    .append(Text.literal(names.toString()).formatted(Formatting.WHITE));
            mc.player.sendMessage(msg, false);
        } else {
            for (Staff s : group) {
                String note = switch (s.presence) {
                    case ONLINE -> "";
                    case SPECTATOR -> " (spectating)";
                    case VANISHED -> " (vanished)";
                };
                sendSingle(mc, s, verb + note, color);
            }
        }
    }

    private void sendSingle(MinecraftClient mc, Staff s, String action, Formatting color) {
        MutableText msg = Text.literal("[Staff] ").formatted(Formatting.AQUA)
                .append(Text.literal(s.name).formatted(Formatting.WHITE))
                .append(Text.literal(" (" + s.rank + ") ").formatted(Formatting.GRAY))
                .append(Text.literal(action).formatted(color));
        mc.player.sendMessage(msg, false);
    }

    private boolean echoesSwitchAlert(Staff s) {
        Sighting seen = sightings.get(s.id);
        if (seen != null && seen.switchAlertTick >= 0 && (tickCount - seen.switchAlertTick) <= SWITCH_ECHO_TICKS) {
            return s.presence == Presence.SPECTATOR
                    ? seen.switchedToSpectator
                    : (s.presence == Presence.ONLINE && !seen.switchedToSpectator);
        }
        return false;
    }

    private RankMatch matchRankCached(PlayerListEntry info, UUID id, String name, boolean checkStars) {
        Team team = info.getScoreboardTeam();
        Text display = info.getDisplayName();
        Text prefix = team == null ? null : team.getPrefix();
        Text suffix = team == null ? null : team.getSuffix();

        Classified last = classified.get(id);
        if (last != null && last.isFor(name, display, team, prefix, suffix)) {
            return last.match;
        }

        String displayStr = display == null ? "" : stripUsernameOnce(stripFormatting(display.getString()), name);
        String prefixStr = prefix == null ? "" : stripFormatting(prefix.getString());
        String suffixStr = suffix == null ? "" : stripFormatting(suffix.getString());
        String teamName = team == null ? "" : team.getName();

        String combined = foldSmallCaps(prefixStr + " " + displayStr + " " + suffixStr + " " + teamName);
        RankMatch match = matchTextRank(combined);

        if (match == null && checkStars && hasStarMarker(prefixStr + displayStr + suffixStr)) {
            match = new RankMatch("STAFF", 55);
        }

        classified.put(id, new Classified(name, display, team, prefix, suffix, match));
        return match;
    }

    private static RankMatch matchTextRank(String text) {
        if (containsAny(text, "co-owner", "co owner", "owner")) return new RankMatch("OWNER", 10);
        if (containsAny(text, "manager")) return new RankMatch("MANAGER", 15);
        if (containsAny(text, "sr-admin", "sr admin", "sr.admin", "head admin", "administrator", "admin")) return new RankMatch("ADMIN", 20);
        if (containsAny(text, "developer", "dev")) return new RankMatch("DEV", 25);
        if (containsAny(text, "sr-mod", "sr mod", "sr.mod", "senior-mod", "senior mod", "srmod")) return new RankMatch("SR MOD", 30);
        if (containsAny(text, "moderator", "mod")) return new RankMatch("MOD", 35);
        if (containsAny(text, "trial-mod", "trial mod", "jr mod", "jrmod")) return new RankMatch("TRIAL MOD", 40);
        if (containsAny(text, "sr-helper", "sr helper", "senior-helper", "senior helper")) return new RankMatch("SR HELPER", 42);
        if (containsAny(text, "helper", "trial-helper", "trial helper", "support")) return new RankMatch("HELPER", 45);
        if (containsAny(text, "staff")) return new RankMatch("STAFF", 50);
        return null;
    }

    private static boolean hasStarMarker(String text) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            for (int marker : STAR_MARKERS) {
                if (cp == marker) return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    private static boolean containsAny(String text, String... tokens) {
        for (String token : tokens) {
            int from = 0;
            int len = token.length();
            while (true) {
                int idx = text.indexOf(token, from);
                if (idx < 0) break;
                boolean startOk = idx == 0 || !isAsciiLetter(text.charAt(idx - 1));
                int end = idx + len;
                boolean endOk = end == text.length() || !isAsciiLetter(text.charAt(end));
                if (startOk && endOk) return true;
                from = idx + 1;
            }
        }
        return false;
    }

    private static boolean isAsciiLetter(char c) {
        return c >= 'a' && c <= 'z';
    }

    private static String stripFormatting(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\u00A7') {
                i++;
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static String stripUsernameOnce(String text, String username) {
        if (text.isEmpty() || username.isEmpty()) return text;
        int idx = text.toLowerCase(Locale.ROOT).indexOf(username.toLowerCase(Locale.ROOT));
        if (idx < 0) return text;
        return text.substring(0, idx) + " " + text.substring(idx + username.length());
    }

    private static String foldSmallCaps(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = Character.toLowerCase(raw.charAt(i));
            c = switch (c) {
                case '\u1D00' -> 'a';
                case '\u0299' -> 'b';
                case '\u1D04' -> 'c';
                case '\u1D05' -> 'd';
                case '\u1D07' -> 'e';
                case '\uA730' -> 'f';
                case '\u0262' -> 'g';
                case '\u029C' -> 'h';
                case '\u026A' -> 'i';
                case '\u1D0A' -> 'j';
                case '\u1D0B' -> 'k';
                case '\u029F' -> 'l';
                case '\u1D0D' -> 'm';
                case '\u0274' -> 'n';
                case '\u1D0F' -> 'o';
                case '\u1D18' -> 'p';
                case '\u0280' -> 'r';
                case '\uA731' -> 's';
                case '\u1D1B' -> 't';
                case '\u1D1C' -> 'u';
                case '\u1D20' -> 'v';
                case '\u1D21' -> 'w';
                case '\u028F' -> 'y';
                case '\u1D22' -> 'z';
                default -> c;
            };
            sb.append(c);
        }
        return sb.toString();
    }

    private static String formatMode(GameMode gm) {
        if (gm == null) return "unknown";
        String n = gm.name().toLowerCase(Locale.ROOT);
        return Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }

    private static String formatAge(long ms) {
        long total = Math.max(0L, ms) / 1000L;
        long hours = total / 3600L;
        long minutes = (total / 60L) % 60L;
        long seconds = total % 60L;
        StringBuilder out = new StringBuilder(8);
        if (hours > 0L) {
            out.append(hours).append(minutes < 10L ? ":0" : ":");
        }
        return out.append(minutes).append(seconds < 10L ? ":0" : ":").append(seconds).toString();
    }

    private void publishHud(long now) {
        List<Staff> all = sorted;
        int total = all.size();
        int cap = Math.max(1, maxRows.intValue());
        int shown = Math.min(total, cap);
        int hidden = Math.max(0, total - shown);

        boolean incRank = showRank.get();
        boolean incPing = showPing.get();
        HudRow[] rows = new HudRow[shown];
        int w = Math.max(152, Gfx.width("STAFF LIST") + Gfx.width(String.valueOf(total)) + 34);

        for (int i = 0; i < shown; i++) {
            Staff s = all.get(i);
            Sighting seen = sightings.get(s.id);
            boolean nearby = seen != null && seen.nearby;
            boolean inRegion = seen != null && seen.marked(now);
            boolean watching = seen != null && seen.watching(now);
            long watchSince = watching ? seen.watchingSince : 0L;
            float dist = nearby ? seen.distance : -1.0f;
            long hlUntil = seen != null ? seen.highlightUntil : 0L;

            rows[i] = new HudRow(s.name, s.rank, s.presence, nearby, inRegion, watching, watchSince, dist, s.ping, hlUntil);

            String sampleRight = buildRightLabel(rows[i], now, incRank, incPing);
            int rowW = 20 + Gfx.width(s.name) + (sampleRight.isEmpty() ? 0 : 12 + Gfx.width(sampleRight)) + 10;
            if (rowW > w) w = rowW;
        }

        if (shown == 0) {
            w = Math.max(w, Gfx.width("No staff online") + 20);
        }
        int h = 23 + Math.max(1, shown) * 12 + (hidden > 0 ? 12 : 0) + 8;
        hudSnap = new HudSnapshot(rows, total, hidden, w, h);
    }

    private static String buildRightLabel(HudRow row, long now, boolean incRank, boolean incPing) {
        StringBuilder sb = new StringBuilder();
        if (row.nearby) {
            sb.append(Math.round(row.distance)).append("m");
        } else if (row.watching) {
            sb.append(formatAge(now - row.watchingSince));
        } else if (row.inRegion) {
            sb.append("REGION");
        }

        if (row.presence == Presence.VANISHED) {
            appendSep(sb, "VANISH");
        } else if (row.presence == Presence.SPECTATOR) {
            appendSep(sb, "SPEC");
        } else if (incRank && !row.rank.isEmpty()) {
            appendSep(sb, row.rank);
        }

        if (incPing && row.ping >= 0) {
            appendSep(sb, row.ping + "ms");
        }
        return sb.toString();
    }

    private static void appendSep(StringBuilder sb, String part) {
        if (!sb.isEmpty()) sb.append(" ");
        sb.append(part);
    }

    private int colorFor(HudRow row) {
        if (row.nearby) return 0xFF000000 | (alertColor.rgb() & 0xFFFFFF);
        if (row.inRegion) return 0xFF000000 | (regionColor.rgb() & 0xFFFFFF);
        if (row.presence != Presence.ONLINE) return 0xFF000000 | (hiddenColor.rgb() & 0xFFFFFF);
        return 0xFF000000 | (onlineColor.rgb() & 0xFFFFFF);
    }

    private static void lookupProfileMethods() {
        if (profileMethodsLookedUp) return;
        profileMethodsLookedUp = true;
        profileNameMethod = findMethod("name", "getName");
        profileIdMethod = findMethod("id", "getId");
    }

    private static Method findMethod(String... names) {
        for (String name : names) {
            try {
                return GameProfile.class.getMethod(name);
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private static String profileName(GameProfile profile) {
        if (profile == null) return "";
        lookupProfileMethods();
        if (profileNameMethod != null) {
            try {
                Object val = profileNameMethod.invoke(profile);
                if (val instanceof String s) return s;
            } catch (Exception ignored) {
            }
        }
        return "";
    }

    private static UUID profileId(GameProfile profile) {
        if (profile == null) return null;
        lookupProfileMethods();
        if (profileIdMethod != null) {
            try {
                Object val = profileIdMethod.invoke(profile);
                if (val instanceof UUID u) return u;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    @Override
    protected int hudWidth(MinecraftClient mc) {
        HudSnapshot snap = hudSnap;
        if (hideWhenEmpty.get() && snap.totalCount == 0) return 0;
        return snap.hudW;
    }

    @Override
    protected int hudHeight(MinecraftClient mc) {
        HudSnapshot snap = hudSnap;
        if (hideWhenEmpty.get() && snap.totalCount == 0) return 0;
        return snap.hudH;
    }

    @Override
    protected void drawHud(DrawContext ctx, MinecraftClient mc, int x, int y) {
        int w = hudWidth(mc);
        int h = hudHeight(mc);
        if (w <= 0 || h <= 0) return;

        HudSnapshot snap = hudSnap;
        long now = System.currentTimeMillis();
        boolean incRank = showRank.get();
        boolean incPing = showPing.get();

        Gfx.bubbleCard(ctx, x, y, w, h, 9, Theme.alpha(Theme.BG_SECOND, 0.88f), Theme.ELECTRIC);
        Gfx.text(ctx, "STAFF LIST", x + 10, y + 7, Theme.ELECTRIC);
        Gfx.textRight(ctx, String.valueOf(snap.totalCount), x + w - 10, y + 7, Theme.alpha(0xFFB8C7D9, 0.88f));
        Gfx.rect(ctx, x + 10, y + 18, w - 20, 1, Theme.alpha(Theme.BORDER, 0.45f));

        int ly = y + 23;
        if (snap.rows.length == 0) {
            Gfx.text(ctx, "No staff online", x + 10, ly, Theme.alpha(0xFFB8C7D9, 0.68f));
            return;
        }

        int flashRgb = alertColor.rgb() & 0xFFFFFF;
        for (int i = 0; i < snap.rows.length; i++) {
            HudRow row = snap.rows[i];
            int col = colorFor(row);

            float alertLvl = row.highlightUntil > now
                    ? Math.min(1.0f, (row.highlightUntil - now) / (float) ALERT_HIGHLIGHT_MS)
                    : 0.0f;
            if (alertLvl > 0.0f) {
                Gfx.rect(ctx, x + 6, ly - 1, w - 12, 10, Theme.alpha(0xFF000000 | flashRgb, 0.24f * alertLvl));
            }

            Gfx.rect(ctx, x + 10, ly + 1, 2, 7, col);
            Gfx.text(ctx, row.name, x + 16, ly, (row.nearby || alertLvl > 0.0f) ? Theme.WHITE : Theme.alpha(0xFFE6EDF5, 0.90f));

            String right = buildRightLabel(row, now, incRank, incPing);
            if (!right.isEmpty()) {
                int rightCol = (row.nearby || row.inRegion || row.presence != Presence.ONLINE)
                        ? col
                        : Theme.alpha(0xFFB8C7D9, 0.80f);
                Gfx.textRight(ctx, right, x + w - 10, ly, rightCol);
            }
            ly += 12;
        }

        if (snap.hiddenCount > 0) {
            Gfx.text(ctx, "+" + snap.hiddenCount + " more", x + 10, ly, Theme.alpha(0xFFB8C7D9, 0.68f));
        }
    }
}
