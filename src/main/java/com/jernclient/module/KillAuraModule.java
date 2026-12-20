package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.passive.AnimalEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.Hand;

/** Attacks hostile mobs (and optionally animals) around you in your singleplayer world. Never targets players. */
public final class KillAuraModule extends GatedModule {
    private final NumberSetting range = add(new NumberSetting("Range", 4.0, 2.0, 6.0, 0.25));
    private final BoolSetting animals = add(new BoolSetting("Animals", false));
    private final BoolSetting needSight = add(new BoolSetting("Line of sight", true));

    public KillAuraModule() { super("Kill Aura", "Automatically attacks hostile mobs near you.", Category.COMBAT); }

    @Override protected void tickGated(MinecraftClient mc, ClientPlayerEntity p) {
        if (p.getAttackCooldownProgress(0.5f) < 1.0f || mc.interactionManager == null) return;
        LivingEntity best = null;
        double bestD = Double.MAX_VALUE;
        for (Entity e : mc.world.getEntities()) {
            if (!(e instanceof LivingEntity le) || le == p || le instanceof PlayerEntity || !le.isAlive()) continue;
            boolean ok = le instanceof Monster || (animals.get() && le instanceof AnimalEntity);
            if (!ok) continue;
            double d = p.distanceTo(le);
            if (d > range.get() || d >= bestD) continue;
            if (needSight.get() && !p.canSee(le)) continue;
            best = le;
            bestD = d;
        }
        if (best == null) return;
        mc.interactionManager.attackEntity(p, best);
        p.swingHand(Hand.MAIN_HAND);
    }
}
