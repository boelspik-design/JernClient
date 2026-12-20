package com.jernclient.module;

import com.jernclient.core.Category;
import com.jernclient.setting.BoolSetting;
import com.jernclient.setting.NumberSetting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.screen.slot.SlotActionType;

public final class AutoTotemModule extends GatedModule {
    private final BoolSetting lowOnly = add(new BoolSetting("Only when low", false));
    private final NumberSetting hearts = add(new NumberSetting("Hearts", 6, 1, 10, 1));
    private int cooldown;

    public AutoTotemModule() { super("Auto Totem", "Moves a Totem of Undying into your offhand.", Category.COMBAT); }

    @Override protected void tickGated(MinecraftClient mc, ClientPlayerEntity p) {
        if (cooldown > 0) { cooldown--; return; }
        if (p.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING) || mc.interactionManager == null) return;
        if (lowOnly.get() && p.getHealth() > hearts.floatValue() * 2f) return;
        for (int i = 0; i < 36; i++) {
            if (!p.getInventory().getStack(i).isOf(Items.TOTEM_OF_UNDYING)) continue;
            int slot = i < 9 ? 36 + i : i;
            mc.interactionManager.clickSlot(p.playerScreenHandler.syncId, slot, 40, SlotActionType.SWAP, p);
            cooldown = 10;
            return;
        }
    }
}
