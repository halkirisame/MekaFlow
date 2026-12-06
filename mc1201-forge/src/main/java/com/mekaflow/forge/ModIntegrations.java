package com.mekaflow.forge;

import net.minecraftforge.fml.ModList;

import java.util.ArrayList;
import java.util.List;

/**
 * Centralized optional-mod presence boundary.
 * All JEI, EMI, Mekanism, AE2, AppMek, and AME integrations must be gated through this class.
 */
public final class ModIntegrations {

    public static final String JEI = "jei";
    public static final String EMI = "emi";
    public static final String MEKANISM = "mekanism";
    public static final String AE2 = "ae2";
    public static final String APPMEK = "appmek";
    public static final String ASTRAL_MEKANISM = "astral_mekanism";
    public static final String MEKANISM_EXTRAS = "mekanism_extras";
    public static final String MEKANISM_EMPOWERED = "mekanism_empowered";
    public static final String EVOLVED_MEKANISM = "evolvedmekanism";
    public static final String EVOLVED_MEKANISM_EXTRAS = "emextras";

    private ModIntegrations() {
    }

    public static boolean isLoaded(String modId) {
        return ModList.get().isLoaded(modId);
    }

    public static String detectSummary() {
        List<String> present = new ArrayList<>();
        for (String id : List.of(JEI, EMI, MEKANISM, AE2, APPMEK, ASTRAL_MEKANISM, MEKANISM_EXTRAS,
                MEKANISM_EMPOWERED, EVOLVED_MEKANISM, EVOLVED_MEKANISM_EXTRAS)) {
            if (isLoaded(id)) {
                present.add(id);
            }
        }
        return present.isEmpty() ? "none" : String.join(", ", present);
    }
}
