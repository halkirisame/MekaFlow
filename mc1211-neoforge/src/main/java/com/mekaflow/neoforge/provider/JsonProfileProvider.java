package com.mekaflow.neoforge.provider;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.AccuracyLevel;
import com.mekaflow.core.model.MachineTier;
import com.mekaflow.core.model.ProcessSpec;
import com.mekaflow.core.model.UpgradeFormulas;
import com.mekaflow.core.model.UpgradeType;
import com.mekaflow.neoforge.MekaFlowNeoForge;
import com.mojang.logging.LogUtils;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.language.IModFileInfo;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Loads user/modpack process profiles from JSON.
 *
 * <p>Profiles are read from {@code <gameDir>/config/mekaflow/providers/*.json} and from the
 * built-in classpath directory {@code data/mekaflow/profiles/}. A profile with
 * {@code "overrideBuiltin": true} is registered at priority 400 so it beats Mekanism/AE2/AME
 * providers; regular profiles use priority 50 and only fill categories no built-in provider
 * recognizes.</p>
 *
 * <p>Malformed files and profiles are logged and skipped. A broken JSON document never prevents
 * the game from starting.</p>
 */
public final class JsonProfileProvider implements ModProcessProvider {

    public static final String PROVIDER_ID = "json_profile";
    public static final int DEFAULT_PRIORITY = 50;
    public static final int OVERRIDE_PRIORITY = 400;
    public static final String USER_OVERRIDES_FILE = "user_overrides.json";

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson PRETTY_GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();
    private static final String BUILTIN_PROFILE_ROOT = "data/mekaflow/profiles";
    private static final String SUPPORTED_FORMULA = "passthrough";

    private static final Map<String, UpgradeType> KNOWN_UPGRADES = createKnownUpgrades();

    private static Map<String, UpgradeType> createKnownUpgrades() {
        Map<String, UpgradeType> map = new TreeMap<>();
        for (UpgradeType type : List.of(
                UpgradeType.MEKANISM_SPEED,
                UpgradeType.MEKANISM_ENERGY,
                UpgradeType.MEKANISM_GAS,
                UpgradeType.AME_STACK,
                UpgradeType.AME_HYPER_SPEED,
                UpgradeType.AME_STARDUST_SPEED,
                UpgradeType.EMPOWERED_SPEED,
                UpgradeType.EMPOWERED_ENERGY,
                UpgradeType.AE2_ACCELERATION,
                UpgradeType.AE2_ACCELERATION_5
        )) {
            map.putIfAbsent(type.id(), type);
        }
        return Map.copyOf(map);
    }

    private static final ProfileStore SHARED_STORE = new ProfileStore();

    private final String providerId;
    private final int priority;
    private final boolean overrideOnly;
    private final ProfileStore store;

    public JsonProfileProvider() {
        this(PROVIDER_ID, DEFAULT_PRIORITY, false, SHARED_STORE);
    }

    private JsonProfileProvider(String providerId, int priority, boolean overrideOnly, ProfileStore store) {
        this.providerId = providerId;
        this.priority = priority;
        this.overrideOnly = overrideOnly;
        this.store = store;
    }

    /**
     * Reloads the shared profile store and returns the two provider views used by the registry:
     * the override view (priority 400) and the regular profile view (priority 50).
     */
    public static List<JsonProfileProvider> createDefaultProviders() {
        SHARED_STORE.reload();
        return List.of(
                new JsonProfileProvider(PROVIDER_ID + "_override", OVERRIDE_PRIORITY, true, SHARED_STORE),
                new JsonProfileProvider(PROVIDER_ID, DEFAULT_PRIORITY, false, SHARED_STORE)
        );
    }

    /**
     * Re-reads all built-in and config profiles. Intended for a user-triggered config reload.
     */
    public static void reloadProfiles() {
        SHARED_STORE.reload();
    }

    @Override
    public String providerId() {
        return providerId;
    }

    @Override
    public int priority() {
        return priority;
    }

    @Override
    public boolean supports(RecipeContext context) {
        if (context == null || context.categoryId() == null || context.categoryId().isBlank()) {
            return false;
        }
        return store.lookup(context.categoryId(), overrideOnly) != null;
    }

    @Override
    public EnrichedRecipe enrich(RecipeContext context) {
        if (context == null) {
            return new EnrichedRecipe(ProcessSpec.unknown(), null, null, 0);
        }
        ProcessSpec spec = store.lookup(context.categoryId(), overrideOnly);
        return spec == null ? EnrichedRecipe.unknown(context) : EnrichedRecipe.of(spec, context);
    }

    /**
     * Persists a user-edited FE/time pair to {@code config/mekaflow/providers/user_overrides.json}
     * and applies it to the live profile map immediately.
     */
    public static void saveUserOverride(String categoryId, BigRational baseTicks, BigRational baseFePerTick) {
        SHARED_STORE.saveUserOverride(categoryId, baseTicks, baseFePerTick);
    }

    /**
     * Convenience overload for values entered as whole numbers in the UI.
     */
    public static void saveUserOverride(String categoryId, long baseTicks, long baseFePerTick) {
        saveUserOverride(categoryId, BigRational.of(baseTicks), BigRational.of(baseFePerTick));
    }

    /**
     * Convenience overload for decimal values entered in the inspector.
     */
    public static void saveUserOverride(String categoryId, double baseTicks, double baseFePerTick) {
        if (!Double.isFinite(baseTicks) || !Double.isFinite(baseFePerTick)) {
            LOGGER.warn("Cannot save MekaFlow user override for {}: ticks/FE must be finite", categoryId);
            return;
        }
        saveUserOverride(categoryId, BigRational.ofDouble(baseTicks), BigRational.ofDouble(baseFePerTick));
    }

    private static Path configDirectory() {
        return FMLPaths.CONFIGDIR.get().resolve("mekaflow").resolve("providers");
    }

    private static void loadDirectory(Path directory,
                                      Map<String, ProcessSpec> overrides,
                                      Map<String, ProcessSpec> defaults) {
        if (directory == null || !Files.isDirectory(directory)) {
            return;
        }
        List<Path> files;
        try (Stream<Path> stream = Files.list(directory)) {
            files = stream
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .sorted(Comparator
                            .comparing((Path path) ->
                                    path.getFileName().toString().equals(USER_OVERRIDES_FILE))
                            .thenComparing(path -> path.getFileName().toString()))
                    .collect(Collectors.toList());
        } catch (IOException exception) {
            LOGGER.warn("Unable to list MekaFlow provider profiles in {}: {}",
                    directory, exception.getMessage());
            return;
        }
        for (Path file : files) {
            try {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                loadProfileText(file.toAbsolutePath().toString(), text, overrides, defaults);
            } catch (Exception exception) {
                LOGGER.warn("Skipping unreadable MekaFlow provider profile {}: {}",
                        file, exception.getMessage());
            }
        }
    }

    private static void loadBuiltInProfiles(Map<String, ProcessSpec> overrides,
                                            Map<String, ProcessSpec> defaults) {
        boolean loadedFromModFile = false;
        try {
            ModList modList = ModList.get();
            if (modList != null) {
                IModFileInfo modFileInfo = modList.getModFileById(MekaFlowNeoForge.MOD_ID);
                if (modFileInfo != null && modFileInfo.getFile() != null) {
                    Path builtinDir = modFileInfo.getFile().findResource("data", "mekaflow", "profiles");
                    if (builtinDir != null && Files.isDirectory(builtinDir)) {
                        loadDirectory(builtinDir, overrides, defaults);
                        loadedFromModFile = true;
                    }
                }
            }
        } catch (RuntimeException exception) {
            LOGGER.warn("Unable to scan MekaFlow mod file built-in profiles: {}", exception.getMessage());
        }
        if (loadedFromModFile) {
            return;
        }
        ClassLoader loader = JsonProfileProvider.class.getClassLoader();
        if (loader == null) {
            loader = ClassLoader.getSystemClassLoader();
        }
        Set<String> seen = new HashSet<>();
        try {
            Enumeration<URL> urls = loader.getResources(BUILTIN_PROFILE_ROOT);
            while (urls.hasMoreElements()) {
                URL url = urls.nextElement();
                try {
                    if ("file".equals(url.getProtocol())) {
                        loadDirectory(Paths.get(url.toURI()), overrides, defaults);
                    } else if ("jar".equals(url.getProtocol())) {
                        loadJarProfiles(url, seen, overrides, defaults);
                    }
                } catch (Exception exception) {
                    LOGGER.warn("Unable to scan built-in MekaFlow profiles at {}: {}",
                            url, exception.getMessage());
                }
            }
        } catch (IOException exception) {
            LOGGER.warn("Unable to enumerate built-in MekaFlow profiles: {}", exception.getMessage());
        }
    }

    private static void loadJarProfiles(URL url,
                                        Set<String> seen,
                                        Map<String, ProcessSpec> overrides,
                                        Map<String, ProcessSpec> defaults) {
        JarFile openedJar;
        try {
            JarURLConnection connection = (JarURLConnection) url.openConnection();
            connection.setUseCaches(false);
            openedJar = connection.getJarFile();
        } catch (IOException exception) {
            LOGGER.warn("Unable to open built-in MekaFlow profile jar {}: {}",
                    url, exception.getMessage());
            return;
        }
        try (JarFile jar = openedJar) {
            List<JarEntry> entries = jar.stream()
                    .filter(entry -> !entry.isDirectory())
                    .filter(entry -> entry.getName().startsWith(BUILTIN_PROFILE_ROOT + "/"))
                    .filter(entry -> entry.getName().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .filter(entry -> entry.getName().indexOf('/', BUILTIN_PROFILE_ROOT.length() + 1) < 0)
                    .sorted(Comparator.comparing(JarEntry::getName))
                    .collect(Collectors.toList());
            for (JarEntry entry : entries) {
                if (!seen.add(jar.getName() + "!" + entry.getName())) {
                    continue;
                }
                try (InputStream input = jar.getInputStream(entry)) {
                    String text = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                    loadProfileText(entry.getName(), text, overrides, defaults);
                } catch (Exception exception) {
                    LOGGER.warn("Skipping unreadable built-in MekaFlow profile {}: {}",
                            entry.getName(), exception.getMessage());
                }
            }
        } catch (IOException exception) {
            LOGGER.warn("Unable to read built-in MekaFlow profiles from {}: {}",
                    url, exception.getMessage());
        }
    }

    private static void loadProfileText(String source,
                                        String rawText,
                                        Map<String, ProcessSpec> overrides,
                                        Map<String, ProcessSpec> defaults) {
        String text = stripBom(rawText);
        if (text.isBlank()) {
            return;
        }
        JsonElement rootElement;
        try {
            rootElement = JsonParser.parseString(text);
        } catch (JsonParseException exception) {
            LOGGER.warn("Skipping MekaFlow provider profile {}: invalid JSON ({})",
                    source, exception.getMessage());
            return;
        }
        if (!rootElement.isJsonObject()) {
            LOGGER.warn("Skipping MekaFlow provider profile {}: root must be a JSON object", source);
            return;
        }
        JsonObject root = rootElement.getAsJsonObject();
        if (root.has("schemaVersion") && !root.get("schemaVersion").isJsonNull()) {
            try {
                int version = root.get("schemaVersion").getAsInt();
                if (version != 1) {
                    LOGGER.warn("MekaFlow provider profile {} uses schemaVersion {} (expected 1); "
                            + "attempting to load anyway", source, version);
                }
            } catch (RuntimeException exception) {
                LOGGER.warn("MekaFlow provider profile {} has a non-numeric schemaVersion", source);
            }
        }
        JsonElement profilesElement = root.get("profiles");
        if (profilesElement == null) {
            LOGGER.debug("Ignoring non-profile MekaFlow JSON file {}", source);
            return;
        }
        if (!profilesElement.isJsonArray()) {
            LOGGER.warn("Skipping MekaFlow provider profile {}: \"profiles\" must be an array", source);
            return;
        }
        int index = 0;
        for (JsonElement element : profilesElement.getAsJsonArray()) {
            try {
                ParsedProfile parsed = parseProfile(element);
                Map<String, ProcessSpec> target = parsed.overrideBuiltin() ? overrides : defaults;
                target.put(parsed.categoryId(), parsed.spec());
            } catch (RuntimeException exception) {
                LOGGER.warn("Skipping profile #{} in {}: {}", index, source, exception.getMessage());
            }
            index++;
        }
    }

    private static ParsedProfile parseProfile(JsonElement element) {
        if (element == null || !element.isJsonObject()) {
            throw new IllegalArgumentException("profile entry must be an object");
        }
        JsonObject object = element.getAsJsonObject();
        String categoryId = readString(object, "categoryId", null);
        if (categoryId == null || categoryId.isBlank()) {
            throw new IllegalArgumentException("categoryId is required");
        }
        categoryId = categoryId.trim();
        boolean overrideBuiltin = readBoolean(object, "overrideBuiltin", false);
        BigRational baseTicks = readRational(object, "baseTicks", null);
        BigRational baseFePerTick = readRational(object, "baseFePerTick", null);
        List<MachineTier> tiers = readTiers(object);
        List<UpgradeType> upgrades = readUpgrades(object);
        String formulaId = readString(object, "formula", SUPPORTED_FORMULA);
        if (formulaId == null || formulaId.isBlank()) {
            formulaId = SUPPORTED_FORMULA;
        }
        formulaId = formulaId.trim();
        if (!SUPPORTED_FORMULA.equals(formulaId)) {
            LOGGER.warn("Profile {} uses unsupported formula '{}'; falling back to {}",
                    categoryId, formulaId, SUPPORTED_FORMULA);
            formulaId = SUPPORTED_FORMULA;
        }
        AccuracyLevel accuracy = readAccuracy(object);
        ProcessSpec spec = new ProcessSpec(
                baseTicks,
                baseFePerTick,
                tiers.get(0),
                tiers,
                upgrades,
                formulaId,
                UpgradeFormulas.passthrough(),
                accuracy
        );
        return new ParsedProfile(categoryId, overrideBuiltin, spec);
    }

    private static List<MachineTier> readTiers(JsonObject object) {
        JsonElement element = object.get("tiers");
        if (element == null || element.isJsonNull()) {
            return List.of(MachineTier.NORMAL);
        }
        if (!element.isJsonArray()) {
            throw new IllegalArgumentException("tiers must be an array");
        }
        List<MachineTier> tiers = new ArrayList<>();
        for (JsonElement tierElement : element.getAsJsonArray()) {
            try {
                tiers.add(parseTier(tierElement));
            } catch (RuntimeException exception) {
                LOGGER.warn("Skipping invalid tier: {}", exception.getMessage());
            }
        }
        return tiers.isEmpty() ? List.of(MachineTier.NORMAL) : List.copyOf(tiers);
    }

    private static MachineTier parseTier(JsonElement element) {
        if (element == null || !element.isJsonObject()) {
            throw new IllegalArgumentException("tier entry must be an object");
        }
        JsonObject object = element.getAsJsonObject();
        String id = readString(object, "id", null);
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("tier id is required");
        }
        id = id.trim();
        String displayName = readString(object, "displayName", id);
        if (displayName == null || displayName.isBlank()) {
            displayName = id;
        }
        int parallelSlots = readInt(object, "parallelSlots", 1);
        BigRational speedMultiplier = readRational(object, "speedMultiplier", BigRational.ONE);
        BigRational energyMultiplier = readRational(object, "energyMultiplier", BigRational.ONE);
        return new MachineTier(id, displayName, parallelSlots, speedMultiplier, energyMultiplier);
    }

    private static List<UpgradeType> readUpgrades(JsonObject object) {
        JsonElement element = object.get("upgrades");
        if (element == null || element.isJsonNull()) {
            return List.of();
        }
        if (!element.isJsonArray()) {
            throw new IllegalArgumentException("upgrades must be an array");
        }
        List<UpgradeType> upgrades = new ArrayList<>();
        for (JsonElement upgradeElement : element.getAsJsonArray()) {
            if (!upgradeElement.isJsonPrimitive()) {
                LOGGER.warn("Skipping non-string upgrade entry");
                continue;
            }
            String id = upgradeElement.getAsString().trim();
            UpgradeType type = KNOWN_UPGRADES.get(id);
            if (type == null) {
                LOGGER.warn("Skipping unknown upgrade id '{}'", id);
                continue;
            }
            if (!upgrades.contains(type)) {
                upgrades.add(type);
            }
        }
        return List.copyOf(upgrades);
    }

    private static AccuracyLevel readAccuracy(JsonObject object) {
        String value = readString(object, "accuracy", null);
        if (value == null || value.isBlank()) {
            return AccuracyLevel.CONFIG_DERIVED;
        }
        try {
            return AccuracyLevel.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            LOGGER.warn("Unknown accuracy '{}'; using CONFIG_DERIVED", value);
            return AccuracyLevel.CONFIG_DERIVED;
        }
    }

    private static BigRational readRational(JsonObject object, String name, BigRational fallback) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull()) {
            if (fallback == null) {
                throw new IllegalArgumentException(name + " is required");
            }
            return fallback;
        }
        BigDecimal value = element.getAsBigDecimal();
        if (value.signum() < 0) {
            throw new IllegalArgumentException(name + " must be >= 0");
        }
        return BigRational.ofDecimal(value);
    }

    private static int readInt(JsonObject object, String name, int fallback) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull()) {
            return fallback;
        }
        BigDecimal value = element.getAsBigDecimal();
        try {
            return value.intValueExact();
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException(name + " must be an integer");
        }
    }

    private static boolean readBoolean(JsonObject object, String name, boolean fallback) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull()) {
            return fallback;
        }
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException(name + " must be a boolean");
        }
        return element.getAsBoolean();
    }

    private static String readString(JsonObject object, String name, String fallback) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull()) {
            return fallback;
        }
        if (!element.isJsonPrimitive()) {
            throw new IllegalArgumentException(name + " must be a string");
        }
        return element.getAsString();
    }

    private static String stripBom(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return text.charAt(0) == '\uFEFF' ? text.substring(1) : text;
    }

    private static BigDecimal jsonNumber(BigRational value) {
        BigDecimal decimal = value.toBigDecimal(12).stripTrailingZeros();
        return decimal.scale() < 0 ? decimal.setScale(0) : decimal;
    }

    private static ProcessSpec userOverrideSpec(BigRational baseTicks, BigRational baseFePerTick) {
        return new ProcessSpec(
                baseTicks,
                baseFePerTick,
                MachineTier.NORMAL,
                List.of(MachineTier.NORMAL),
                List.of(),
                SUPPORTED_FORMULA,
                UpgradeFormulas.passthrough(),
                AccuracyLevel.USER_DEFINED
        );
    }

    private record ParsedProfile(String categoryId, boolean overrideBuiltin, ProcessSpec spec) {
    }

    /**
     * Immutable snapshot store shared by the override and regular provider views.
     */
    private static final class ProfileStore {

        private volatile Map<String, ProcessSpec> overrideProfiles = Map.of();
        private volatile Map<String, ProcessSpec> defaultProfiles = Map.of();
        private volatile boolean loaded;

        private void ensureLoaded() {
            if (loaded) {
                return;
            }
            synchronized (this) {
                if (!loaded) {
                    reload();
                }
            }
        }

        private synchronized void reload() {
            Map<String, ProcessSpec> overrides = new TreeMap<>();
            Map<String, ProcessSpec> defaults = new TreeMap<>();
            loadBuiltInProfiles(overrides, defaults);
            loadDirectory(configDirectory(), overrides, defaults);
            overrideProfiles = Map.copyOf(overrides);
            defaultProfiles = Map.copyOf(defaults);
            loaded = true;
        }

        private ProcessSpec lookup(String categoryId, boolean overrideOnly) {
            ensureLoaded();
            if (categoryId == null) {
                return null;
            }
            String key = categoryId.trim();
            if (key.isEmpty()) {
                return null;
            }
            return (overrideOnly ? overrideProfiles : defaultProfiles).get(key);
        }

        private synchronized void saveUserOverride(String rawCategoryId,
                                                   BigRational baseTicks,
                                                   BigRational baseFePerTick) {
            ensureLoaded();
            String categoryId = rawCategoryId == null ? "" : rawCategoryId.trim();
            if (categoryId.isEmpty()) {
                LOGGER.warn("Cannot save a MekaFlow user override without a category id");
                return;
            }
            if (baseTicks == null || baseFePerTick == null
                    || baseTicks.isNegative() || baseFePerTick.isNegative()) {
                LOGGER.warn("Cannot save MekaFlow user override for {}: ticks/FE must be >= 0",
                        categoryId);
                return;
            }

            Path file = configDirectory().resolve(USER_OVERRIDES_FILE);
            JsonObject root;
            JsonArray profiles;
            if (Files.isRegularFile(file)) {
                try {
                    String text = stripBom(Files.readString(file, StandardCharsets.UTF_8));
                    if (text.isBlank()) {
                        root = newRoot();
                        profiles = root.getAsJsonArray("profiles");
                    } else {
                        JsonElement parsed = JsonParser.parseString(text);
                        if (!parsed.isJsonObject()) {
                            throw new IllegalArgumentException("root must be a JSON object");
                        }
                        root = parsed.getAsJsonObject();
                        JsonElement profilesElement = root.get("profiles");
                        if (profilesElement == null || profilesElement.isJsonNull()) {
                            profiles = new JsonArray();
                            root.add("profiles", profiles);
                        } else if (!profilesElement.isJsonArray()) {
                            throw new IllegalArgumentException("\"profiles\" must be an array");
                        } else {
                            profiles = profilesElement.getAsJsonArray();
                        }
                    }
                } catch (Exception exception) {
                    LOGGER.warn("Refusing to overwrite unreadable {}: {}", file, exception.getMessage());
                    return;
                }
            } else {
                root = newRoot();
                profiles = root.getAsJsonArray("profiles");
            }

            JsonArray filtered = new JsonArray();
            for (JsonElement element : profiles) {
                if (element != null && element.isJsonObject()) {
                    JsonElement idElement = element.getAsJsonObject().get("categoryId");
                    if (idElement != null && idElement.isJsonPrimitive()
                            && categoryId.equals(idElement.getAsString().trim())) {
                        continue;
                    }
                }
                filtered.add(element);
            }
            filtered.add(buildUserOverrideJson(categoryId, baseTicks, baseFePerTick));
            root.add("profiles", filtered);
            if (!root.has("schemaVersion")) {
                root.addProperty("schemaVersion", 1);
            }

            try {
                Path parent = file.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Path temporary = file.resolveSibling(file.getFileName().toString() + ".tmp");
                Files.writeString(temporary, PRETTY_GSON.toJson(root) + System.lineSeparator(),
                        StandardCharsets.UTF_8);
                try {
                    Files.move(temporary, file,
                            StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException exception) {
                    Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException exception) {
                LOGGER.warn("Unable to save MekaFlow user override {}: {}",
                        file, exception.getMessage());
                return;
            }

            Map<String, ProcessSpec> next = new TreeMap<>(overrideProfiles);
            next.put(categoryId, userOverrideSpec(baseTicks, baseFePerTick));
            overrideProfiles = Map.copyOf(next);
        }

        private static JsonObject newRoot() {
            JsonObject root = new JsonObject();
            root.addProperty("schemaVersion", 1);
            root.add("profiles", new JsonArray());
            return root;
        }

        private static JsonObject buildUserOverrideJson(String categoryId,
                                                        BigRational baseTicks,
                                                        BigRational baseFePerTick) {
            JsonObject profile = new JsonObject();
            profile.addProperty("categoryId", categoryId);
            profile.addProperty("overrideBuiltin", true);
            profile.addProperty("baseTicks", jsonNumber(baseTicks));
            profile.addProperty("baseFePerTick", jsonNumber(baseFePerTick));
            profile.addProperty("formula", SUPPORTED_FORMULA);
            profile.addProperty("accuracy", AccuracyLevel.USER_DEFINED.name());

            JsonArray tiers = new JsonArray();
            JsonObject normal = new JsonObject();
            normal.addProperty("id", MachineTier.NORMAL.id());
            normal.addProperty("displayName", MachineTier.NORMAL.displayName());
            normal.addProperty("parallelSlots", MachineTier.NORMAL.parallelSlots());
            normal.addProperty("speedMultiplier", jsonNumber(MachineTier.NORMAL.speedMultiplier()));
            normal.addProperty("energyMultiplier", jsonNumber(MachineTier.NORMAL.energyMultiplier()));
            tiers.add(normal);
            profile.add("tiers", tiers);
            return profile;
        }
    }
}
