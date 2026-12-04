package com.mekaflow.neoforge.client;

import appeng.menu.me.common.MEStorageMenu;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.neoforge.ae2.Ae2StockMapper;
import net.minecraft.client.Minecraft;
import net.minecraft.world.inventory.AbstractContainerMenu;

import java.util.Map;
import java.util.Optional;

/**
 * Client-only Mode B capture from the currently open AE2 terminal.
 *
 * <p>This class touches AE2 and Minecraft client types, so it is loaded only through the
 * {@code ModIntegrations.AE2} guarded reflection bridge in {@link ClientStockEvents}.</p>
 */
public final class Ae2ClientStockCapture {

    private Ae2ClientStockCapture() {
    }

    public static void captureNow() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null) {
            return;
        }

        AbstractContainerMenu menu = minecraft.player.containerMenu;
        if (!(menu instanceof MEStorageMenu storageMenu)) {
            return;
        }

        Optional<Map<ResourceKey, BigRational>> snapshot =
                Ae2StockMapper.snapshotClientRepo(storageMenu);
        snapshot.ifPresent(stock ->
                ClientStockCache.updateClientTerminalSnapshot(stock, System.currentTimeMillis()));
    }
}
