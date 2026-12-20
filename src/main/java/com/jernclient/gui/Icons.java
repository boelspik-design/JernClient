package com.jernclient.gui;

import net.minecraft.client.gui.DrawContext;

import java.util.Map;

/** Tiny 9x9 pixel icons for the category headers. */
public final class Icons {
    private static final Map<String, String[]> MAPS = Map.of(
        "move", new String[] {
            "....#....", "...###...", "....#....", ".#..#..#.", "#########",
            ".#..#..#.", "....#....", "...###...", "....#...."},
        "hud", new String[] {
            ".#######.", "#.......#", "#.......#", "#.......#", "#.......#",
            ".#######.", "....#....", "...###...", "........."},
        "house", new String[] {
            "....#....", "...###...", "..#####..", ".#######.", "#########",
            ".##...##.", ".##...##.", ".##...##.", "........."},
        "eye", new String[] {
            ".........", "..#####..", ".#.....#.", "#..###..#", "#.#####.#",
            "#..###..#", ".#.....#.", "..#####..", "........."},
        "dots", new String[] {
            ".........", ".##...##.", ".##...##.", ".........", ".........",
            ".##...##.", ".##...##.", ".........", "........."},
        "star", new String[] {
            "....#....", "....#....", "...###...", "#########", ".#######.",
            "..#####..", "..##.##..", ".##...##.", "#.......#"},
        "sword", new String[] {
            "........#", ".......##", "......##.", "#....##..", ".#..##...",
            "..####...", "...##....", "..#.##...", ".##..#..."},
        "gear", new String[] {
            "....#....", ".#.###.#.", "..#####..", ".###.###.", "####.####",
            ".###.###.", "..#####..", ".#.###.#.", "....#...."}
    );

    private Icons() {}

    public static void draw(DrawContext c, String name, int x, int y, int color) {
        String[] m = MAPS.get(name);
        if (m == null) return;
        for (int r = 0; r < m.length; r++)
            for (int col = 0; col < m[r].length(); col++)
                if (m[r].charAt(col) == '#') c.fill(x + col, y + r, x + col + 1, y + r + 1, color);
    }
}
