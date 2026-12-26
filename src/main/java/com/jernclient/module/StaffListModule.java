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
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.text.TextColor;
import net.minecraft.world.World;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Lists online players from the tab list matching staff rank text, colored icons, or custom entries. */
public final class StaffListModule extends HudModule {
    // Optional: lowercase usernames for known staff without a visible rank tag.
    // Example: Set.of("staffname1", "staffname2")
    private static final Set<String> CUSTOM_STAFF = Set.of();

    // Optional: exact Unicode codepoints printed by "Log tab icons" (useful for pre-colored resource-pack glyphs).
    // Example: Set.of(0xE001, 0xE002)
    private static final Set<Integer> CUSTOM_ICON_CODES = Set.of();

    private final BoolSetting detectIcons = add(new BoolSetting("Detect icons", true));
    private final BoolSetting matchRedPink = add(new BoolSetting("Red/pink icons", true));
    private final BoolSetting matchPurple = add(new BoolSetting("Purple icons", true));
    private final BoolSetting matchGreen = add(new BoolSetting("Green icons", true));
    private final BoolSetting matchGold = add(new BoolSetting("Gold icons", false));
    private final BoolSetting logTabIcons = add(new BoolSetting("Log tab icons", false));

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

    private record StyledChar(int cp, int rgb) {}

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
    private boolean lastLogTabIcons = false;

    public StaffListModule() {
        super("Staff List",
              "Lists online players from the tab list with staff rank tags, colored icons, or matching names.",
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
        h = 31 * h + (detectIcons.get() ? 1 : 0);
        h = 31 * h + (matchRedPink.get() ? 1 : 0);
        h = 31 * h + (matchPurple.get() ? 1 : 0);
        h = 31 * h + (matchGreen.get() ? 1 : 0);
        h = 31 * h + (matchGold.get() ? 1 : 0);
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
        lastLogTabIcons = false;
    }

    @Override
    public void onTick(MinecraftClient mc) {
        if (mc == null || mc.player == null || mc.world == null) {
            if (hudSnap != EMPTY_SNAP) onDisable();
            return;
        }

        long now = System.currentTimeMillis();
        int cfg = configHash();
        boolean logNow = logTabIcons.get();
        boolean shouldLog = logNow && !lastLogTabIcons;
        lastLogTabIcons = logNow;

        boolean worldChanged = mc.world != lastWorld;
        boolean cfgChanged = cfg != lastConfigHash;

        if (!worldChanged && !cfgChanged && !shouldLog && (now - lastRefreshMs) < refreshMs.intValue()) {
            return;
        }

        lastWorld = mc.world;
        lastConfigHash = cfg;
        lastRefreshMs = now;
        rebuildSnapshot(mc, shouldLog);
    }

    private void rebuildSnapshot(MinecraftClient mc, boolean shouldLog) {
        ClientPlayNetworkHandler handler = mc.getNetworkHandler();
        if (handler == null || mc.player == null || mc.world == null) {
            hudSnap = EMPTY_SNAP;
            return;
        }

        boolean doIcons = detectIcons.get();
        boolean doRedPink = matchRedPink.get();
        boolean doPurple = matchPurple.get();
        boolean doGreen = matchGreen.get();
        boolean doGold = matchGold.get();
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

        int logged = 0;
        List<StaffEntry> matches = new ArrayList<>();

        for (PlayerListEntry entry : handler.getPlayerList()) {
            GameProfile profile = entry.getProfile();
            UUID id = profileId(profile);
            if (skipSelf && id != null && id.equals(selfId)) continue;

            String username = profileName(profile);
            Text display = entry.getDisplayName();
            Team team = entry.getScoreboardTeam();
            Text prefix = team != null ? team.getPrefix() : null;
            Text suffix = team != null ? team.getSuffix() : null;

            List<StyledChar> prefixChars = new ArrayList<>();
            List<StyledChar> displayChars = new ArrayList<>();
            List<StyledChar> suffixChars = new ArrayList<>();
            collectStyledChars(prefix, prefixChars);
            collectStyledChars(display, displayChars);
            collectStyledChars(suffix, suffixChars);

            if (username.isEmpty() && !displayChars.isEmpty()) {
                username = toPlainString(displayChars).trim();
            }
            if (username.isEmpty()) continue;

            // Remove the player's own username before scanning rank text or icons.
            removeUsername(displayChars, username);

            List<StyledChar> allRankChars = new ArrayList<>(prefixChars.size() + displayChars.size() + suffixChars.size() + 2);
            allRankChars.addAll(prefixChars);
            allRankChars.add(new StyledChar(' ', -1));
            allRankChars.addAll(displayChars);
            allRankChars.add(new StyledChar(' ', -1));
            allRankChars.addAll(suffixChars);

            if (shouldLog && logged < 20) {
                String iconDump = formatIconDump(allRankChars);
                if (!iconDump.isEmpty()) {
                    System.out.println("[StaffList] " + username + " -> " + iconDump);
                    logged++;
                }
            }

            String folded = foldSmallCaps(toPlainString(allRankChars));
            RankMatch match = matchRank(folded, doBuilders);

            if (match == null && CUSTOM_STAFF.contains(username.toLowerCase(Locale.ROOT))) {
                match = new RankMatch("STAFF", 35, Tier.HELPER);
            }

            if (match == null && doIcons) {
                match = matchIcons(allRankChars, doRedPink, doPurple, doGreen, doGold);
            }

            if (match == null) continue;

            boolean isNearby = doNearby && id != null && nearbyIds.contains(id);
            matches.add(new StaffEntry(username, match.label, match.priority, match.tier, entry.getLatency(), isNearby));
        }

        if (shouldLog && logged == 0) {
            System.out.println("[StaffList] No non-ASCII prefix/display symbols found in current tab list.");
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

    private static void collectStyledChars(Text text, List<StyledChar> out) {
        if (text == null) return;
        text.<Void>visit((style, part) -> {
            TextColor tc = style.getColor();
            int baseRgb = tc != null ? (tc.getRgb() & 0xFFFFFF) : -1;
            int activeRgb = baseRgb;

            for (int i = 0; i < part.length(); ) {
                char ch = part.charAt(i);
                if (ch == '\u00A7' && i + 1 < part.length()) {
                    char code = Character.toLowerCase(part.charAt(i + 1));
                    if (code == 'x') {
                        int hex = parseSectionHex(part, i);
                        if (hex >= 0) {
                            activeRgb = hex;
                            i += 14;
                            continue;
                        }
                    } else if (code == 'r') {
                        activeRgb = baseRgb;
                        i += 2;
                        continue;
                    } else {
                        int leg = legacyColorRgb(code);
                        if (leg >= 0) {
                            activeRgb = leg;
                            i += 2;
                            continue;
                        }
                        if (code == 'k' || code == 'l' || code == 'm' || code == 'n' || code == 'o') {
                            i += 2;
                            continue;
                        }
                    }
                }

                int cp = part.codePointAt(i);
                out.add(new StyledChar(cp, activeRgb));
                i += Character.charCount(cp);
            }
            return Optional.empty();
        }, Style.EMPTY);
    }

    private static int parseSectionHex(String part, int start) {
        if (start + 13 >= part.length()) return -1;
        int rgb = 0;
        for (int k = 0; k < 6; k++) {
            if (part.charAt(start + 2 + k * 2) != '\u00A7') return -1;
            int d = Character.digit(part.charAt(start + 3 + k * 2), 16);
            if (d < 0) return -1;
            rgb = (rgb << 4) | d;
        }
        return rgb;
    }

    private static int legacyColorRgb(char code) {
        return switch (code) {
            case '0' -> 0x000000;
            case '1' -> 0x0000AA;
            case '2' -> 0x00AA00;
            case '3' -> 0x00AAAA;
            case '4' -> 0xAA0000;
            case '5' -> 0xAA00AA;
            case '6' -> 0xFFAA00;
            case '7' -> 0xAAAAAA;
            case '8' -> 0x555555;
            case '9' -> 0x5555FF;
            case 'a' -> 0x55FF55;
            case 'b' -> 0x55FFFF;
            case 'c' -> 0xFF5555;
            case 'd' -> 0xFF55FF;
            case 'e' -> 0xFFFF55;
            case 'f' -> 0xFFFFFF;
            default -> -1;
        };
    }

    private static String toPlainString(List<StyledChar> chars) {
        StringBuilder sb = new StringBuilder(chars.size());
        for (StyledChar sc : chars) {
            sb.appendCodePoint(sc.cp);
        }
        return sb.toString();
    }

    private static void removeUsername(List<StyledChar> chars, String username) {
        if (chars.isEmpty() || username.isEmpty()) return;
        String target = username.toLowerCase(Locale.ROOT);
        int tLen = target.length();
        for (int i = 0; i <= chars.size() - tLen; i++) {
            boolean match = true;
            for (int j = 0; j < tLen; j++) {
                int cp = chars.get(i + j).cp;
                if (cp > 127 || Character.toLowerCase((char) cp) != target.charAt(j)) {
                    match = false;
                    break;
                }
            }
            if (match) {
                chars.subList(i, i + tLen).clear();
                return;
            }
        }
    }

    private static RankMatch matchIcons(List<StyledChar> chars,
                                        boolean doRedPink, boolean doPurple, boolean doGreen, boolean doGold) {
        RankMatch best = null;
        for (StyledChar sc : chars) {
            if (!isIconCandidate(sc.cp)) continue;

            RankMatch candidate = null;
            if (CUSTOM_ICON_CODES.contains(sc.cp)) {
                candidate = new RankMatch("ICON", 70, Tier.HIGH);
            } else if (sc.rgb >= 0) {
                candidate = classifyIconColor(sc.rgb, doRedPink, doPurple, doGreen, doGold);
            }

            if (candidate != null && (best == null || candidate.priority > best.priority)) {
                best = candidate;
            }
        }
        return best;
    }

    private static RankMatch classifyIconColor(int rgb,
                                               boolean doRedPink, boolean doPurple, boolean doGreen, boolean doGold) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;

        int max = Math.max(r, Math.max(g, b));
        int min = Math.min(r, Math.min(g, b));
        int delta = max - min;
        if (max == 0 || delta == 0) return null;

        float val = max / 255.0f;
        float sat = delta / (float) max;
        if (val < 0.25f || sat < 0.30f) return null;

        float hue;
        if (max == r) {
            hue = 60.0f * (((g - b) / (float) delta + 6.0f) % 6.0f);
        } else if (max == g) {
            hue = 60.0f * (((b - r) / (float) delta) + 2.0f);
        } else {
            hue = 60.0f * (((r - g) / (float) delta) + 4.0f);
        }

        if (doRedPink && (hue >= 318.0f || hue <= 20.0f)) {
            return new RankMatch("RED", 75, Tier.HIGH);
        }
        if (doPurple && hue >= 258.0f && hue < 318.0f) {
            return new RankMatch("PURPLE", 65, Tier.BUILDER);
        }
        if (doGold && hue > 20.0f && hue <= 70.0f) {
            return new RankMatch("GOLD", 55, Tier.MOD);
        }
        if (doGreen && hue >= 85.0f && hue <= 175.0f) {
            return new RankMatch("GREEN", 45, Tier.HELPER);
        }
        return null;
    }

    private static boolean isIconCandidate(int cp) {
        if (CUSTOM_ICON_CODES.contains(cp)) return true;
        if (cp <= 0x7F) return false;
        if (isSmallCaps(cp)) return false;
        if (Character.isWhitespace(cp) || Character.isLetterOrDigit(cp)) return false;

        int type = Character.getType(cp);
        if (type == Character.CONTROL || type == Character.FORMAT
                || type == Character.NON_SPACING_MARK || type == Character.SPACE_SEPARATOR) {
            return false;
        }
        return type == Character.PRIVATE_USE
                || type == Character.OTHER_SYMBOL
                || type == Character.MATH_SYMBOL
                || (cp >= 0x25A0 && cp <= 0x27BF)
                || (cp >= 0x2B00 && cp <= 0x2BFF);
    }

    private static String formatIconDump(List<StyledChar> chars) {
        StringBuilder sb = new StringBuilder();
        for (StyledChar sc : chars) {
            if (!isIconCandidate(sc.cp)) continue;
            if (!sb.isEmpty()) sb.append(", ");
            sb.append(String.format(Locale.ROOT, "U+%04X", sc.cp));
            if (sc.rgb >= 0) {
                sb.append(String.format(Locale.ROOT, " (#%06X)", sc.rgb));
            } else {
                sb.append(" (no-color)");
            }
        }
        return sb.toString();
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

    private static char foldChar(int cp) {
        if (cp > 0xFFFF) return 0;
        char c = Character.toLowerCase((char) cp);
        return switch (c) {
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
    }

    private static boolean isSmallCaps(int cp) {
        if (cp > 0xFFFF) return false;
        char lower = Character.toLowerCase((char) cp);
        return foldChar(cp) != lower;
    }

    private static String foldSmallCaps(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            if (cp <= 0xFFFF) {
                sb.append(foldChar(cp));
            } else {
                sb.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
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
