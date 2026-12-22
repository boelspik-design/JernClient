public void blockEsp(int bx, int by, int bz, boolean fill, boolean outline, int fillColor, int outlineColor, int thick) {
        blockEsp(bx, by, bz, fill, outline, false, 1.0f, fillColor, outlineColor, thick);
    }

    /** Full ESP box: translucent fill + optional glow halo + scaled outline in a single projection pass. */
    public void blockEsp(int bx, int by, int bz, boolean fill, boolean outline, boolean glow, float size,
                         int fillColor, int outlineColor, int thick) {
        double pad = (1.0 - size) * 0.5;
        double dx0 = (bx + pad) - cx, dy0 = (by + pad) - cy, dz0 = (bz + pad) - cz;
        double dx1 = dx0 + size, dy1 = dy0 + size, dz1 = dz0 + size;

        boolean anyIn = false;
        boolean allIn = true;
        double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;

        for (int i = 0; i < 8; i++) {
            double dx = (i == 1 || i == 2 || i == 5 || i == 6) ? dx1 : dx0;
            double dy = (i >= 4) ? dy1 : dy0;
            double dz = (i == 2 || i == 3 || i == 6 || i == 7) ? dz1 : dz0;

            double px = dx * rx + dz * rz;
            double py = dx * ux + dy * uy + dz * uz;
            double pz = dx * fx + dy * fy + dz * fz;

            px8[i] = px;
            py8[i] = py;
            pz8[i] = pz;

            if (pz > NEAR) {
                anyIn = true;
                double sx = (px / pz * invTanHalfAspect * 0.5 + 0.5) * w;
                double sy = (0.5 - py / pz * invTanHalf * 0.5) * h;
                sx8[i] = sx;
                sy8[i] = sy;
                if (sx < minX) minX = sx;
                if (sx > maxX) maxX = sx;
                if (sy < minY) minY = sy;
                if (sy > maxY) maxY = sy;
            } else {
                allIn = false;
            }
        }

        if (!anyIn) return;
        if (allIn && (maxX < -2 || minX > w + 2 || maxY < -2 || minY > h + 2)) return;

        if (fill && allIn && (maxX - minX) < w && (maxY - minY) < h) {
            int fx0 = Math.max(0, (int) Math.floor(minX));
            int fy0 = Math.max(0, (int) Math.floor(minY));
            int fw = Math.min(w, (int) Math.ceil(maxX)) - fx0;
            int fh = Math.min(h, (int) Math.ceil(maxY)) - fy0;
            if (fw > 1 && fh > 1) {
                Gfx.rect(ctx, fx0, fy0, fw, fh, fillColor);
            }
        }

        if (outline) {
            int haloColor = glow ? Theme.alpha(outlineColor, ((outlineColor >>> 24) / 255f) * 0.18f) : 0;
            int glowThick = Math.max(thick + 2, thick * 3);

            for (int[] e : EDGES) {
                int a = e[0], b = e[1];
                if (pz8[a] > NEAR && pz8[b] > NEAR) {
                    double sx0 = sx8[a], sy0 = sy8[a], sx1 = sx8[b], sy1 = sy8[b];
                    if ((sx0 < -2 && sx1 < -2) || (sx0 > w + 2 && sx1 > w + 2)
                            || (sy0 < -2 && sy1 < -2) || (sy0 > h + 2 && sy1 > h + 2)) {
                        continue;
                    }
                    if (glow) Gfx.line(ctx, sx0, sy0, sx1, sy1, haloColor, glowThick, w, h);
                    Gfx.line(ctx, sx0, sy0, sx1, sy1, outlineColor, thick, w, h);
                } else {
                    if (glow) drawClippedEdge(px8[a], py8[a], pz8[a], px8[b], py8[b], pz8[b], haloColor, glowThick);
                    drawClippedEdge(px8[a], py8[a], pz8[a], px8[b], py8[b], pz8[b], outlineColor, thick);
                }
            }
        }
    }
