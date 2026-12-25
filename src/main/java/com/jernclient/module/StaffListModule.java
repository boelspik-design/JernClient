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
import net.minecraft.text.Text;
import net.minecraft.world.World;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** Displays online players from the tab list who have staff ranks or match custom staff usernames. */
public final class StaffListModule extends HudModule {
    // Optional: add lowercase usernames for known staff who don't have a visible rank tag.
    // Example: Set.of("staffname1", "staffname2")
    private static final Set<String> CUSTOM_STAFF = Set.of();

    private final BoolSetting showRank = add(new BoolSetting("Show rank", true));
    private final BoolSetting showPing = add(new BoolSetting("Show ping", true));
    private final BoolSetting markNearby = add(new BoolSetting("Mark nearby", true));
    private final BoolSetting includeBuilders = add(new BoolSetting("Include builders", false));
    private final BoolSetting ignoreSelf = add(new BoolSetting("Ignore self", true));
    private final BoolSetting hideWhenEmpty = add(new BoolSetting("Hide if empty", false));
    private final ModeSetting sortMode = add(new ModeSetting("Sort", "Rank", "Rank", "Name", "Ping"));
    private final NumberSetting maxRows = add(new NumberSetting("Max rows", 10, 1, 24, 1));
    private final NumberSetting refreshMs = add(new NumberSetting("Refresh (ms)", 500, 100, 3000, 100));

    private final ColorSetting highColor = add(new ColorSetting("High Rank Color", 0xFFFF3B5C));
    private final ColorSetting modColor = add(new ColorSetting("Mod Color", 0xFFFFB703));
    private final ColorSetting helperColor = add(new ColorSetting("Helper Color", 0xFF2DD4BF));
    private final ColorSetting builderColor = add(new ColorSetting("Builder Color", 0xFFA855F7));

    private enum Tier { HIGH, MOD, HELPER, BUILDER }

    private record RankMatch(String label, int priority, Tier tier) {}

    private record StaffEntry(String name, String rank, int priority, Tier tier, int ping, boolean nearby) {}

    private record HudRow(String left, String right, Tier tier, boolean nearby) {}

    private record HudSnapshot(HudRow[] rows, int totalCount, int hiddenCount, int hudW, int hudH) {}

    private static final HudSnapshot EMPTY_SNAP = new HudSnapshot(new HudRow[0], 0, 0, 148, 43);

    private static boolean profileMethodsLookedUp;
    private static Method profileNameMethod;
    private static Method profileIdMethod;

    private volatile HudSnapshot hudSnap = EMPTY_SNAP;
    private World lastWorld = null;
    private long lastRefreshMs = 0L;
    private int lastConfigHash = 0;

    public StaffListModule() {
        super("Staff List",
              "Lists online players from the tab list with staff rank tags or matching names.",
              Category.VISUALS, false, "Top Left", 8, 196);
    }

    private int colorOf(Tier tier) {
        return switch (tier) {
            case HIGH -> 0xFF000000 | (highColor.rgb() & 0xFFFFFF);
            case MOD -> 0xFF000000 | (modColor.rgb() & 0xFFFFFF);
            case HELPER -> 0xFF000000 | (helperColor.rgb() & 0xFFFFFF);
            case BUILDER -> 0xFF000000 | (builderColor.rgb() & 0xFFFFFF);
        };
    }

    private int configHash() {
        int h = sortMode.get().hashCode();
        h = 31 * h + (showRank.get() ? 1 : 0);
        h = 31 * h + (showPing.get() ? 1 : 0);
        h = 31 * h + (markNearby.get() ? 1 : 0);
        h = 31 * h + (includeBuilders.get() ? 1 : 0);
        h = 31 * h + (ignoreSelf.get() ? 1 : 0);
        h = 31 * h + maxRows.intValue();
        return h;
    }

    @Override
    protected void onDisable() {
        hudSnap = EMPTY_SNAP;
        lastWorld = null;
        lastRefreshMs = 0L;
        lastConfigHash = 0;
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (mc == null || mc.player == null || mc.world == null) {
            if (hudSnap != EMPTY_SNAP) onDisable();
            return;
        }

        long now = System.currentTimeMillis();
        int cfg = configHash();
        boolean worldChanged = mc.world != lastWorld;
        boolean cfgChanged = cfg != lastConfigHash;

        if (!worldChanged && !cfgChanged && (now - lastRefreshMs) < refreshMs.intValue()) {
            return;
        }

        lastWorld = mc.world;
        lastConfigHash = cfg;
        lastRefreshMs = now;
        rebuildSnapshot(mc);
    }

    private void rebuildSnapshot(MinecraftClient mc) {
        ClientPlayNetworkHandler handler = mc.getNetworkHandler();
        if (handler == null || mc.player == null || mc.world == null) {
            hudSnap = EMPTY_SNAP;
            return;
        }

        boolean doNearby = markNearby.get();
        boolean doBuilders = includeBuilders.get();
        boolean skipSelf = ignoreSelf.get();
        UUID selfId = mc.player.getUuid();

        Set<UUID> nearbyIds = new HashSet<>();
        if (doNearby) {
            for (PlayerEntity p : mc.world.getPlayers()) {
                if (p != mc.player) {
                    nearbyIds.add(p.getUuid());
                }
            }
        }

        List<StaffEntry> matches = new ArrayList<>();
        for (PlayerListEntry entry : handler.getPlayerList()) {
            GameProfile profile = entry.getProfile();
            UUID id = profileId(profile);
            if (skipSelf && id != null && id.equals(selfId)) continue;

            String username = profileName(profile);
            Text display = entry.getDisplayName();
            String displayRaw = display != null ? display.getString() : "";
            String cleanDisplay = stripFormatting(displayRaw).trim();

            if (username.isEmpty()) {
                username = cleanDisplay;
            }
            if (username.isEmpty()) continue;

            Team team = entry.getScoreboardTeam();
            String prefixRaw = (team != null && team.getPrefix() != null) ? team.getPrefix().getString() : "";
            String suffixRaw = (team != null && team.getSuffix() != null) ? team.getSuffix().getString() : "";

            // Remove the player's own username before scanning rank text to avoid false positives like "ModFan"
            String displayWithoutName = stripUsernameOnce(cleanDisplay, username);
            String combinedRank = stripFormatting(prefixRaw) + " " + displayWithoutName + " " + stripFormatting(suffixRaw);
            String folded = foldSmallCaps(combinedRank);

            RankMatch match = matchRank(folded, doBuilders);
            if (match == null && CUSTOM_STAFF.contains(username.toLowerCase(Locale.ROOT))) {
                match = new RankMatch("STAFF", 35, Tier.HELPER);
            }
            if (match == null) continue;

            boolean isNearby = doNearby && id != null && nearbyIds.contains(id);
            matches.add(new StaffEntry(username, match.label, match.priority, match.tier, entry.getLatency(), isNearby));
        }

        if (sortMode.is("Name")) {
            matches.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        } else if (sortMode.is("Ping")) {
            matches.sort((a, b) -> {
                int pa = a.ping < 0 ? Integer.MAX_VALUE : a.ping;
                int pb = b.ping < 0 ? Integer.MAX_VALUE : b.ping;
                int cmp = Integer.compare(pa, pb);
                if (cmp != 0) return cmp;
                cmp = Integer.compare(b.priority, a.priority);
                if (cmp != 0) return cmp;
                return a.name.compareToIgnoreCase(b.name);
            });
        } else {
            matches.sort((a, b) -> {
                int cmp = Integer.compare(b.priority, a.priority);
                if (cmp != 0) return cmp;
                return a.name.compareToIgnoreCase(b.name);
            });
        }

        int total = matches.size();
        int cap = Math.max(1, maxRows.intValue());
        int shown = Math.min(total, cap);
        int hidden = Math.max(0, total - shown);

        boolean incRank = showRank.get();
        boolean incPing = showPing.get();
        HudRow[] rows = new HudRow[shown];
        int w = Math.max(148, Gfx.width("STAFF LIST") + Gfx.width(String.valueOf(total)) + 34);

        for (int i = 0; i < shown; i++) {
            StaffEntry e = matches.get(i);
            StringBuilder right = new StringBuilder();
            if (incRank) right.append(e.rank);
            if (e.nearby) {
                if (!right.isEmpty()) right.append("  ");
                right.append("NEAR");
            }
            if (incPing && e.ping >= 0) {
                if (!right.isEmpty()) right.append("  ");
                right.append(e.ping).append("ms");
            }
            String rightStr = right.toString();
            rows[i] = new HudRow(e.name, rightStr, e.tier, e.nearby);

            int rowW = 20 + Gfx.width(e.name) + (rightStr.isEmpty() ? 0 : 12 + Gfx.width(rightStr)) + 10;
            if (rowW > w) w = rowW;
        }

        if (shown == 0) {
            w = Math.max(w, Gfx.width("No staff visible") + 20);
        }
        int h = 23 + Math.max(1, shown) * 12 + (hidden > 0 ? 12 : 0) + 8;
        hudSnap = new HudSnapshot(rows, total, hidden, w, h);
    }

    private static RankMatch matchRank(String text, boolean includeBuilders) {
        if (containsAny(text, "co-owner", "co owner", "founder", "owner")) {
            return new RankMatch("OWNER", 100, Tier.HIGH);
        }
        if (containsAny(text, "manager", "mgr", "director", "executive")) {
            return new RankMatch("MANAGER", 90, Tier.HIGH);
        }
        if (containsAny(text, "head admin", "head-admin", "sr admin", "sr.admin", "senior admin", "administrator", "admin")) {
            return new RankMatch("ADMIN", 85, Tier.HIGH);
        }
        if (containsAny(text, "lead dev", "developer", "dev")) {
            return new RankMatch("DEV", 80, Tier.HIGH);
        }
        if (containsAny(text, "head mod", "head-mod", "sr mod", "sr.mod", "senior mod", "srmod")) {
            return new RankMatch("SR MOD", 70, Tier.MOD);
        }
        if (containsAny(text, "moderator", "mod")) {
            return new RankMatch("MOD", 60, Tier.MOD);
        }
        if (containsAny(text, "jr mod", "jr.mod", "jrmod", "trial mod", "t-mod")) {
            return new RankMatch("JR MOD", 50, Tier.MOD);
        }
        if (containsAny(text, "sr helper", "trial helper", "t-helper", "helper", "support")) {
            return new RankMatch("HELPER", 40, Tier.HELPER);
        }
        if (containsAny(text, "staff", "gamemaster", "enforcer", "warden", "operator")) {
            return new RankMatch("STAFF", 35, Tier.HELPER);
        }
        if (includeBuilders && containsAny(text, "build team", "builder")) {
            return new RankMatch("BUILDER", 20, Tier.BUILDER);
        }
        return null;
    }

    private static boolean containsAny(String text, String... tokens) {
        for (String token : tokens) {
            if (containsToken(text, token)) return true;
        }
        return false;
    }

    private static boolean containsToken(String text, String token) {
        int from = 0;
        int len = token.length();
        while (true) {
            int idx = text.indexOf(token, from);
            if (idx < 0) return false;
            boolean startOk = idx == 0 || !isAsciiLetter(text.charAt(idx - 1));
            int end = idx + len;
            boolean endOk = end == text.length() || !isAsciiLetter(text.charAt(end));
            if (startOk && endOk) return true;
            from = idx + 1;
        }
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
                i++; // skip section sign and following format code
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static String stripUsernameOnce(String text, String username) {
        if (text.isEmpty() || username.isEmpty()) return text;
        String lowerText = text.toLowerCase(Locale.ROOT);
        String lowerName = username.toLowerCase(Locale.ROOT);
        int idx = lowerText.indexOf(lowerName);
        if (idx < 0) return text;
        return text.substring(0, idx) + " " + text.substring(idx + username.length());
    }

    // Converts lowercase text and common Unicode small-caps rank fonts back to plain ASCII.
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
        Gfx.bubbleCard(ctx, x, y, w, h, 9, Theme.alpha(Theme.BG_SECOND, 0.88f), Theme.ELECTRIC);
        Gfx.text(ctx, "STAFF LIST", x + 10, y + 7, Theme.ELECTRIC);
        Gfx.textRight(ctx, String.valueOf(snap.totalCount), x + w - 10, y + 7, Theme.alpha(0xFFB8C7D9, 0.88f));
        Gfx.rect(ctx, x + 10, y + 18, w - 20, 1, Theme.alpha(Theme.BORDER, 0.45f));

        int ly = y + 23;
        if (snap.rows.length == 0) {
            Gfx.text(ctx, "No staff visible", x + 10, ly, Theme.alpha(0xFFB8C7D9, 0.68f));
            return;
        }

        for (int i = 0; i < snap.rows.length; i++) {
            HudRow row = snap.rows[i];
            int col = colorOf(row.tier);
            Gfx.rect(ctx, x + 10, ly + 1, 2, 7, col);
            Gfx.text(ctx, row.left, x + 16, ly, row.nearby ? Theme.WHITE : Theme.alpha(0xFFE6EDF5, 0.90f));
            if (!row.right.isEmpty()) {
                Gfx.textRight(ctx, row.right, x + w - 10, ly, row.nearby ? col : Theme.alpha(0xFFB8C7D9, 0.80f));
            }
            ly += 12;
        }

        if (snap.hiddenCount > 0) {
            Gfx.text(ctx, "+" + snap.hiddenCount + " more", x + 10, ly, Theme.alpha(0xFFB8C7D9, 0.68f));
        }
    }
}
