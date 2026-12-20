package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;

/** Colored outline on the block you are looking at. */
public final class BlockOverlayModule extends Module implements HudOverlay {
    private final ColorSetting color = add(new ColorSetting("Color", 0x00BFFF));
    private final NumberSetting width = add(new NumberSetting("Line width", 2, 1, 3, 1));

    public BlockOverlayModule() {
        super("Block Overlay", "Highlights the block you are looking at with a colored outline.", Category.VISUALS, false);
    }

    @Override public void renderOverlay(DrawContext ctx, MinecraftClient mc, float delta) {
        if (mc.world == null || !(mc.crosshairTarget instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) return;
        Overlay3D o = Overlay3D.begin(ctx, mc, delta);
        if (o == null) return;
        var bp = hit.getBlockPos();
        o.blockBox(bp.getX(), bp.getY(), bp.getZ(), 0xFF000000 | color.rgb(), width.intValue());
    }
}
