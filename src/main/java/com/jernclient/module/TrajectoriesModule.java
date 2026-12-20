package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.core.Module;
import com.jernclient.render.Gate;
import com.jernclient.render.HudOverlay;
import com.jernclient.render.Overlay3D;
import com.jernclient.setting.ColorSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.BowItem;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

/** Shows where a thrown pearl, snowball, egg or drawn arrow will land. */
public final class TrajectoriesModule extends Module implements HudOverlay {
    private final ColorSetting color = add(new ColorSetting("Color", 0x00BFFF));
    private final NumberSetting width = add(new NumberSetting("Line width", 1, 1, 3, 1));

    public TrajectoriesModule() {
        super("Trajectories", "Predicts the path of ender pearls, snowballs, eggs and arrows. Singleplayer only.",
              Category.RENDER, false);
    }

    @Override public void renderOverlay(DrawContext ctx, MinecraftClient mc, float delta) {
        if (!Gate.ok(mc)) return;
        ClientPlayerEntity p = mc.player;
        Item it = p.getMainHandStack().getItem();
        double speed, gravity;
        if (it == Items.ENDER_PEARL || it == Items.SNOWBALL || it == Items.EGG) {
            speed = 1.5;
            gravity = 0.03;
        } else if (it instanceof BowItem && p.isUsingItem()) {
            float pull = BowItem.getPullProgress(p.getItemUseTime());
            if (pull < 0.1f) return;
            speed = pull * 3.0;
            gravity = 0.05;
        } else {
            return;
        }
        Overlay3D o = Overlay3D.begin(ctx, mc, delta);
        if (o == null) return;
        int col = 0xFF000000 | color.rgb(), w = width.intValue();
        Vec3d prev = p.getCameraPosVec(delta).subtract(0, 0.1, 0);
        Vec3d vel = p.getRotationVec(delta).multiply(speed);
        for (int i = 0; i < 160; i++) {
            Vec3d next = prev.add(vel);
            BlockPos bp = BlockPos.ofFloored(next);
            BlockState bs = mc.world.getBlockState(bp);
            o.line3(prev.x, prev.y, prev.z, next.x, next.y, next.z, col, w);
            if (!bs.getCollisionShape(mc.world, bp).isEmpty()) {
                o.blockBox(bp.getX(), bp.getY(), bp.getZ(), col, w);
                break;
            }
            if (next.y < mc.world.getBottomY()) break;
            prev = next;
            vel = vel.multiply(0.99).subtract(0, gravity, 0);
        }
    }
}
