package com.mekaflow.neoforge.ae2;

import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.menu.me.common.GridInventoryEntry;
import appeng.menu.me.common.IClientRepo;
import appeng.menu.me.common.MEStorageMenu;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import com.mekaflow.neoforge.ModIntegrations;
import com.mekaflow.neoforge.extract.IngredientKeyMapper;
import com.mojang.logging.LogUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Maps AE2 keys to MekaFlow's canonical resource identity.
 *
 * <p>This class references AE2 types directly and must only be class-loaded after
 * {@link ModIntegrations#AE2} has been confirmed present. Applied Mekanistics is an entirely
 * optional layer inside this class: its key type is matched by name and every access only uses
 * the shared {@link AEKey} API, so a missing or changed AppMek never breaks the AE2 integration.
 *
 * <p>On 1.21.1 the Applied Mekanistics key has no form discriminator; every chemical is mapped to
 * {@link ResourceKind#CHEMICAL}.</p>
 */
public final class Ae2StockMapper {

    private static final String APPMEK_KEY_CLASS = "me.ramidzkh.mekae2.ae2.MekanismKey";
    private static final Logger LOGGER = LogUtils.getLogger();

    private Ae2StockMapper() {
    }

    /**
     * Maps one AE key to the same canonical key used by chart nodes.
     */
    public static Optional<ResourceKey> mapKey(AEKey key) {
        if (key == null) {
            return Optional.empty();
        }
        if (key instanceof AEItemKey itemKey) {
            return mapItem(itemKey);
        }
        if (key instanceof AEFluidKey fluidKey) {
            return mapFluid(fluidKey);
        }
        return mapAppMek(key);
    }

    /**
     * Captures every stored entry of the client-side ME terminal repository.
     *
     * <p>An empty {@link Optional} means the menu has no client repository yet. A present but
     * empty map is a valid snapshot of an empty network and must clear the previous cache.</p>
     */
    public static Optional<Map<ResourceKey, BigRational>> snapshotClientRepo(MEStorageMenu menu) {
        if (menu == null || menu.getLinkStatus() == null || !menu.getLinkStatus().connected()) {
            return Optional.empty();
        }
        IClientRepo repo = menu.getClientRepo();
        if (repo == null) {
            return Optional.empty();
        }

        Map<ResourceKey, BigRational> snapshot = new HashMap<>();
        for (GridInventoryEntry entry : repo.getAllEntries()) {
            if (entry == null) {
                continue;
            }
            long stored = entry.getStoredAmount();
            if (stored <= 0L) {
                continue;
            }
            Optional<ResourceKey> mapped = mapKey(entry.getWhat());
            if (mapped.isEmpty()) {
                continue;
            }
            snapshot.merge(mapped.get(), BigRational.of(stored), BigRational::add);
        }
        return Optional.of(Map.copyOf(snapshot));
    }

    private static Optional<ResourceKey> mapItem(AEItemKey itemKey) {
        return IngredientKeyMapper.fromItemStack(itemKey.toStack(1))
                .map(IngredientKeyMapper.Conversion::key);
    }

    private static Optional<ResourceKey> mapFluid(AEFluidKey fluidKey) {
        ResourceLocation id = BuiltInRegistries.FLUID.getKey(fluidKey.getFluid());
        if (id == null) {
            return Optional.empty();
        }
        return Optional.of(ResourceKey.fluid(id.toString(), fluidKey.getDisplayName().getString()));
    }

    private static Optional<ResourceKey> mapAppMek(AEKey key) {
        if (!ModIntegrations.isLoaded(ModIntegrations.APPMEK)
                || !APPMEK_KEY_CLASS.equals(key.getClass().getName())) {
            return Optional.empty();
        }

        try {
            ResourceLocation id = key.getId();
            if (id == null) {
                return Optional.empty();
            }
            return Optional.of(new ResourceKey(
                    ResourceKind.CHEMICAL,
                    id.toString(),
                    "",
                    key.getDisplayName().getString()
            ));
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.debug("Unable to map an Applied Mekanistics key: {}", exception.getMessage());
            return Optional.empty();
        }
    }
}
