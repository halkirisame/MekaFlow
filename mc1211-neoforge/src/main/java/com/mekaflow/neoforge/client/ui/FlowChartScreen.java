package com.mekaflow.neoforge.client.ui;

import com.mekaflow.core.graph.CalculationMode;
import com.mekaflow.core.graph.ChartDirection;
import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.graph.FlowNode;
import com.mekaflow.core.graph.GraphMode;
import com.mekaflow.core.graph.NodeKind;
import com.mekaflow.core.index.RecipeTierPolicy;
import com.mekaflow.core.layout.ChartLayout;
import com.mekaflow.core.layout.LayoutDirection;
import com.mekaflow.core.layout.NodeLayout;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.math.QuantityFormatter;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.UpgradeType;
import com.mekaflow.neoforge.MekaFlowNeoForge;
import com.mekaflow.neoforge.extract.UnifiedRecipeCollector;
import com.mekaflow.neoforge.extract.ViewerNavigationBridge;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Interactive MekaFlow chart screen styled after Minecraft's vanilla GUI.
 *
 * <p>Uses a responsive 1-row (WIDE) or 2-row (NORMAL/COMPACT) stone toolbar, a dark
 * advancement-style canvas, a collapsible right-edge inspector, and an on-demand centered
 * {@link SummaryModal} toggled by the "Materials" button or {@code B}.</p>
 */
public class FlowChartScreen extends Screen {

    public static final int TOOLBAR_HEIGHT_WIDE = 26;
    public static final int TOOLBAR_HEIGHT_TWO_ROW = 48;

    private static final int BTN_H = 20;
    private static final int ROW_1_Y = 3;
    private static final int ROW_2_Y = 25;
    private static final int GAP = 2;
    /*
     * Z layers. Item icons occupy roughly [z+142, z+158] of the layer they are drawn in, so each
     * layer that may cover icons starts above the icons of the layers below it.
     * canvas/toolbar 0 (icons up to ~160) < minimap/inspector 200 (icons up to ~360)
     * < dropdown/toast 400 (vanilla tooltips are also drawn at 400) < summary modal 500.
     */
    private static final float Z_PANELS = 200.0f;
    private static final float Z_POPUP = 400.0f;
    private static final float Z_MODAL = 500.0f;
    private static final int TEXT_VALID = 0xFFE0E0E0;
    private static final int TEXT_INVALID = 0xFFFF5555;

    /** Fully upgraded first (the default), then reduced, then none; each paired with its label key. */
    private static final List<Map<String, Integer>> UPGRADE_PRESETS = List.of(
            ChartSettings.DEFAULT_UPGRADE_PRESET,
            Map.of(UpgradeType.MEKANISM_SPEED.id(), 8, UpgradeType.MEKANISM_GAS.id(), 8),
            Map.of(UpgradeType.MEKANISM_SPEED.id(), 4, UpgradeType.MEKANISM_GAS.id(), 8),
            Map.of(UpgradeType.MEKANISM_GAS.id(), 8),
            Map.of()
    );
    private static final List<String> UPGRADE_PRESET_KEYS = List.of(
            "screen.mekaflow.preset.full",
            "screen.mekaflow.preset.spd8",
            "screen.mekaflow.preset.spd4",
            "screen.mekaflow.preset.gas",
            "screen.mekaflow.preset.off"
    );

    private final Screen parentScreen;
    private final ChartSessionState session = ChartSessionState.getInstance();
    private final ChartExportController exportController = new ChartExportController();
    private final NodeInspectorPanel inspector;
    private final SummaryModal summaryModal;
    /** Bottom-left canvas row of the machines the chart needs. */
    private final MachineStrip machineStrip;
    /** AE2 / AppMek loaded. Without them the ME-only controls are shown disabled (§2.4). */
    private final boolean meAvailable = SummaryModal.isMeAvailable();

    // Toolbar widgets
    private int toolbarHeight = TOOLBAR_HEIGHT_TWO_ROW;
    private boolean compactMode;
    /** Short calculation / UG / pattern labels: COMPACT, or WIDE when the full labels do not fit one row. */
    private boolean shortLabels;
    private final List<int[]> toolbarDividers = new ArrayList<>(8);
    private int targetLabelX = -1;
    private int targetLabelY = -1;

    private Button backButton;
    private Button directionButton;
    private Button calculationButton;
    @Nullable
    private Button graphModeButton;
    @Nullable
    private Button layoutButton;
    @Nullable
    private Button viewMenuButton;
    private Button fitButton;
    /** Recipe selection pattern (§2.4 #8b); opens a dropdown of {@link RecipeTierPolicy} values. */
    private Button patternButton;
    /** Pattern button shows only the value (no prefix): COMPACT, WIDE short labels, or a narrow NORMAL row 1. */
    private boolean patternShortLabel;
    @Nullable
    private Button stockButton;
    @Nullable
    private Button refreshButton;
    @Nullable
    private Button meMenuButton;
    private Button presetButton;
    private Button fileMenuButton;
    private EditBox targetBox;
    private EditBox searchBox;

    // Custom vanilla-bevel Materials button with icon + count badge
    private int summaryBtnX;
    private int summaryBtnY;
    private int summaryBtnW;
    private int summaryBtnH = BTN_H;

    // Dropdown menu state
    @Nullable
    private OpenDropdown activeDropdown;

    private int upgradePresetIndex;
    private boolean draggingCanvas;
    private boolean draggingMinimap;
    private double lastMouseX;
    private double lastMouseY;
    @Nullable
    private String hoveredNodeId;
    private boolean hoveredMachineIcon;
    @Nullable
    private ChartCanvasRenderer.MinimapRect frameMinimapRect;

    // Cached node tooltip
    @Nullable
    private FlowGraph cachedTooltipGraph;
    @Nullable
    private String cachedTooltipNodeId;
    private boolean cachedTooltipMachine;
    @Nullable
    private Language cachedTooltipLanguage;
    @Nullable
    private List<Component> cachedTooltipLines;

    public FlowChartScreen(@Nullable Screen parentScreen) {
        super(Component.translatable("screen.mekaflow.title"));
        this.parentScreen = parentScreen;
        this.inspector = new NodeInspectorPanel(session);
        this.inspector.setStatusSink(exportController::status);
        this.inspector.setOnChartNavigated(this::onChartNavigated);
        this.summaryModal = new SummaryModal(session);
        this.summaryModal.setStatusSink(exportController::status);
        this.summaryModal.setOnChartNavigated(this::onChartNavigated);
        this.summaryModal.setOnFocusNode(this::focusNodeOnCanvas);
        this.machineStrip = new MachineStrip(session);
        this.machineStrip.setOnFocusNode(nodeLayout -> {
            playClickSound();
            focusNodeOnCanvas(nodeLayout);
        });
        this.machineStrip.setOnMachineRecipe(machineKey -> {
            playClickSound();
            if (!ViewerNavigationBridge.showRecipes(machineKey)) {
                exportController.status(tr("screen.mekaflow.status.no_machine_recipe"));
            }
        });
        this.machineStrip.setOnOpenList(() -> {
            playClickSound();
            session.setSummaryTab(MachineStrip.SUMMARY_MACHINES_TAB);
            summaryModal.open();
        });
        if (session.graph() == null) {
            session.recompute();
        }
    }

    public ChartSessionState session() {
        return session;
    }

    public ChartViewport viewport() {
        return session.viewport();
    }

    public ChartExportController exportController() {
        return exportController;
    }

    @Nullable
    public String hoveredNodeId() {
        return hoveredNodeId;
    }

    @Override
    protected void init() {
        super.init();
        activeDropdown = null;
        toolbarDividers.clear();
        graphModeButton = null;
        layoutButton = null;
        viewMenuButton = null;
        stockButton = null;
        refreshButton = null;
        meMenuButton = null;
        targetLabelX = -1;
        targetLabelY = -1;

        syncPresetIndexFromConfig();
        compactMode = width < 480;
        shortLabels = compactMode;

        String fileText = compactMode ? tr("screen.mekaflow.menu.compact") : tr("screen.mekaflow.menu.file");
        String targetLabel = tr("screen.mekaflow.label.target");

        // Cycling buttons are sized for their widest value, so a longer label never overflows
        // the width chosen here (the buttons are only rebuilt on init).
        int backW = 20;
        int dirW = Math.max(48, maxLabelWidth("screen.mekaflow.direction.upstream",
                "screen.mekaflow.direction.downstream", "screen.mekaflow.direction.bidirectional") + 12);
        int calcW = calcButtonWidth(shortLabels);
        int graphW = Math.max(52, maxLabelWidth("screen.mekaflow.graph.dag", "screen.mekaflow.graph.tree") + 12);
        int layoutW = Math.max(44, maxLabelWidth("screen.mekaflow.layout.lr", "screen.mekaflow.layout.tb") + 12);
        int fitW = Math.max(28, font.width(tr("screen.mekaflow.button.fit")) + 10);
        int stockW = Math.max(50, maxLabelWidth("screen.mekaflow.stock.on", "screen.mekaflow.stock.off") + 12);
        int refreshW = 20;
        int presetW = presetButtonWidth(shortLabels);
        int patternW = patternButtonWidth(shortLabels);
        int fileW = compactMode ? 22 : Math.max(52, font.width(fileText) + 12);
        int targetLblW = font.width(targetLabel) + 3;
        int targetBoxW = compactMode ? 36 : 48;
        summaryBtnW = computeSummaryButtonWidth(compactMode);

        // Determine if WIDE 1-row fits cleanly without colliding (search box at its 80px minimum)
        int fixedW = 4 + backW + GAP + dirW + GAP + GAP + graphW + GAP + layoutW
                + 8 + targetLblW + targetBoxW + 8 + 80
                + 8 + fitW + 8 + 8 + stockW + GAP + refreshW + GAP + 8 + fileW
                + 8 + summaryBtnW + 4;
        boolean useWideSingleRow = !compactMode && width >= 720
                && width >= fixedW + calcW + presetW + patternW;
        if (!compactMode && width >= 720 && !useWideSingleRow) {
            // §2.4 degradation: short labels for calculation (3), UG (10) and pattern (8b) before going to 2 rows.
            int shortCalcW = calcButtonWidth(true);
            int shortPresetW = presetButtonWidth(true);
            int shortPatternW = patternButtonWidth(true);
            if (width >= fixedW + shortCalcW + shortPresetW + shortPatternW) {
                useWideSingleRow = true;
                shortLabels = true;
                calcW = shortCalcW;
                presetW = shortPresetW;
                patternW = shortPatternW;
            }
        }
        patternShortLabel = shortLabels;
        toolbarHeight = useWideSingleRow ? TOOLBAR_HEIGHT_WIDE : TOOLBAR_HEIGHT_TWO_ROW;

        if (useWideSingleRow) {
            buildWideToolbar(backW, dirW, calcW, graphW, layoutW, targetLblW, targetBoxW,
                    fitW, patternW, stockW, refreshW, presetW, fileW);
        } else if (!compactMode) {
            buildNormalToolbar(backW, dirW, calcW, graphW, layoutW, targetLblW, targetBoxW,
                    fitW, patternW, stockW, refreshW, presetW, fileW);
        } else {
            buildCompactToolbar(backW, dirW, calcW, targetLblW, targetBoxW, fitW, patternW, presetW, fileW);
        }

        updateButtonLabels();
        if (session.consumeFitPending()) {
            fitToChart();
        }
    }

    private void buildWideToolbar(int backW, int dirW, int calcW, int graphW, int layoutW,
                                  int targetLblW, int targetBoxW, int fitW, int patternW, int stockW,
                                  int refreshW, int presetW, int fileW) {
        int x = 4;
        int y = ROW_1_Y;
        backButton = addToolbarButton(x, y, backW, b -> onNavigateBack());
        x += backW + GAP;
        directionButton = addToolbarButton(x, y, dirW, b -> cycleDirection(1));
        x += dirW + GAP;
        calculationButton = addToolbarButton(x, y, calcW, b -> cycleCalculationMode(1));
        x += calcW + GAP;
        graphModeButton = addToolbarButton(x, y, graphW, b -> cycleGraphMode());
        x += graphW + GAP;
        layoutButton = addToolbarButton(x, y, layoutW, b -> toggleLayoutDirection());
        x += layoutW;

        x = addDivider(x, y);
        targetLabelX = x;
        targetLabelY = y + 6;
        x += targetLblW;
        targetBox = createTargetBox(x, y + 2, targetBoxW, 16);
        x += targetBoxW;

        x = addDivider(x, y);
        int rightClusterW = 8 + fitW + 8 + patternW + 8 + stockW + GAP + refreshW + GAP + presetW
                + 8 + fileW + 8 + summaryBtnW + 4;
        int searchW = clamp(width - x - rightClusterW, 80, 160);
        searchBox = createSearchBox(x, y + 2, searchW, 16);
        x += searchW;

        x = addDivider(x, y);
        fitButton = addToolbarButton(x, y, fitW, b -> fitToChart());
        x += fitW;

        x = addDivider(x, y);
        patternButton = addToolbarButton(x, y, patternW, b -> togglePatternDropdown());
        x += patternW;

        x = addDivider(x, y);
        stockButton = addToolbarButton(x, y, stockW, b -> toggleStockDiff());
        x += stockW + GAP;
        refreshButton = addToolbarButton(x, y, refreshW, b -> session.requestMeStock());
        x += refreshW + GAP;
        presetButton = addToolbarButton(x, y, presetW, b -> cycleUpgradePreset(1));
        x += presetW;

        x = addDivider(x, y);
        fileMenuButton = addToolbarButton(x, y, fileW, b -> toggleFileDropdown());

        summaryBtnX = width - summaryBtnW - 4;
        summaryBtnY = y;
    }

    private void buildNormalToolbar(int backW, int dirW, int calcW, int graphW, int layoutW,
                                    int targetLblW, int targetBoxW, int fitW, int patternW, int stockW,
                                    int refreshW, int presetW, int fileW) {
        // Row 1: Navigation, mode buttons, Fit, pattern, and right-aligned Materials button
        int x = 4;
        int y1 = ROW_1_Y;
        summaryBtnX = width - summaryBtnW - 4;
        summaryBtnY = y1;
        int row1MaxX = summaryBtnX - 4;

        // Scale down row-1 buttons slightly if needed so nothing overlaps Materials button.
        // The pattern button is reserved at its short width; it gets the full label when room is left.
        int shortPatternW = patternButtonWidth(true);
        int rawLeft = backW + GAP + dirW + GAP + calcW + GAP + graphW + GAP + layoutW + 8 + fitW
                + 8 + shortPatternW;
        int availLeft = Math.max(120, row1MaxX - 4);
        double scale = rawLeft > availLeft ? (double) availLeft / rawLeft : 1.0d;
        int sBack = Math.max(18, (int) Math.floor(backW * scale));
        int sDir = Math.max(36, (int) Math.floor(dirW * scale));
        int sCalc = Math.max(36, (int) Math.floor(calcW * scale));
        int sGraph = Math.max(36, (int) Math.floor(graphW * scale));
        int sLayout = Math.max(32, (int) Math.floor(layoutW * scale));
        int sFit = Math.max(24, (int) Math.floor(fitW * scale));
        int sPattern = Math.max(20, (int) Math.floor(shortPatternW * scale));

        backButton = addToolbarButton(x, y1, sBack, b -> onNavigateBack());
        x += sBack + GAP;
        directionButton = addToolbarButton(x, y1, sDir, b -> cycleDirection(1));
        x += sDir + GAP;
        calculationButton = addToolbarButton(x, y1, sCalc, b -> cycleCalculationMode(1));
        x += sCalc + GAP;
        graphModeButton = addToolbarButton(x, y1, sGraph, b -> cycleGraphMode());
        x += sGraph + GAP;
        layoutButton = addToolbarButton(x, y1, sLayout, b -> toggleLayoutDirection());
        x += sLayout;
        if (x + 8 + sFit <= row1MaxX) {
            x = addDivider(x, y1);
        } else {
            x += GAP;
        }
        fitButton = addToolbarButton(x, y1, Math.min(sFit, Math.max(20, row1MaxX - x)), b -> fitToChart());
        x += fitButton.getWidth();
        if (x + 8 + sPattern <= row1MaxX) {
            x = addDivider(x, y1);
        } else {
            x += GAP;
        }
        int patternAvail = row1MaxX - x;
        patternShortLabel = patternW > patternAvail;
        int patternActualW = patternShortLabel ? Math.min(sPattern, Math.max(20, patternAvail)) : patternW;
        patternButton = addToolbarButton(x, y1, patternActualW, b -> togglePatternDropdown());

        // Row 2: Target qty, Search, ME controls, UG preset, File dropdown
        int x2 = 4;
        int y2 = ROW_2_Y;
        targetLabelX = x2;
        targetLabelY = y2 + 6;
        x2 += targetLblW;
        targetBox = createTargetBox(x2, y2 + 2, targetBoxW, 16);
        x2 += targetBoxW;

        x2 = addDivider(x2, y2);
        int rightRow2 = 8 + stockW + GAP + refreshW + GAP + presetW + 8 + fileW + 4;
        int searchW = clamp(width - x2 - rightRow2, 64, 180);
        searchBox = createSearchBox(x2, y2 + 2, searchW, 16);
        x2 += searchW;

        x2 = addDivider(x2, y2);
        stockButton = addToolbarButton(x2, y2, stockW, b -> toggleStockDiff());
        x2 += stockW + GAP;
        refreshButton = addToolbarButton(x2, y2, refreshW, b -> session.requestMeStock());
        x2 += refreshW + GAP;
        presetButton = addToolbarButton(x2, y2, presetW, b -> cycleUpgradePreset(1));
        x2 += presetW;

        x2 = addDivider(x2, y2);
        fileMenuButton = addToolbarButton(x2, y2, Math.min(fileW, Math.max(24, width - x2 - 4)),
                b -> toggleFileDropdown());
    }

    private void buildCompactToolbar(int backW, int dirW, int calcW, int targetLblW, int targetBoxW,
                                     int fitW, int patternW, int presetW, int fileW) {
        // Row 1: [<-][Upstream][Batch][View v][Fit][Pattern v] ... [Materials]
        int y1 = ROW_1_Y;
        summaryBtnX = width - summaryBtnW - 4;
        summaryBtnY = y1;
        int row1MaxX = summaryBtnX - 4;

        String viewText = tr("screen.mekaflow.menu.view");
        int viewW = Math.max(38, font.width(viewText) + 10);
        int rawLeft = backW + GAP + dirW + GAP + calcW + GAP + viewW + GAP + fitW + GAP + patternW;
        int avail = Math.max(100, row1MaxX - 4);
        double scale = rawLeft > avail ? (double) avail / rawLeft : 1.0d;
        int sBack = Math.max(18, (int) Math.floor(backW * scale));
        int sDir = Math.max(34, (int) Math.floor(dirW * scale));
        int sCalc = Math.max(32, (int) Math.floor(calcW * scale));
        int sView = Math.max(32, (int) Math.floor(viewW * scale));
        int sFit = Math.max(22, (int) Math.floor(fitW * scale));
        int sPattern = Math.max(20, (int) Math.floor(patternW * scale));

        int x = 4;
        backButton = addToolbarButton(x, y1, sBack, b -> onNavigateBack());
        x += sBack + GAP;
        directionButton = addToolbarButton(x, y1, sDir, b -> cycleDirection(1));
        x += sDir + GAP;
        calculationButton = addToolbarButton(x, y1, sCalc, b -> cycleCalculationMode(1));
        x += sCalc + GAP;
        viewMenuButton = addToolbarButton(x, y1, sView, b -> toggleViewDropdown());
        x += sView + GAP;
        fitButton = addToolbarButton(x, y1, Math.min(sFit, Math.max(20, row1MaxX - x)), b -> fitToChart());
        x += fitButton.getWidth() + GAP;
        patternButton = addToolbarButton(x, y1, Math.min(sPattern, Math.max(20, row1MaxX - x)),
                b -> togglePatternDropdown());

        // Row 2: Target [64] | [Search...] | [ME v][UG][≡ v]
        int y2 = ROW_2_Y;
        int x2 = 4;
        targetLabelX = x2;
        targetLabelY = y2 + 6;
        x2 += targetLblW;
        targetBox = createTargetBox(x2, y2 + 2, targetBoxW, 16);
        x2 += targetBoxW;

        x2 = addDivider(x2, y2);
        String meText = tr("screen.mekaflow.menu.me");
        int meW = Math.max(34, font.width(meText) + 10);
        int rightRow2 = 8 + meW + GAP + presetW + GAP + fileW + 4;
        int searchW = clamp(width - x2 - rightRow2, 48, 130);
        searchBox = createSearchBox(x2, y2 + 2, searchW, 16);
        x2 += searchW;

        x2 = addDivider(x2, y2);
        meMenuButton = addToolbarButton(x2, y2, meW, b -> toggleMeDropdown());
        x2 += meW + GAP;
        presetButton = addToolbarButton(x2, y2, presetW, b -> cycleUpgradePreset(1));
        x2 += presetW + GAP;
        fileMenuButton = addToolbarButton(x2, y2, Math.min(fileW, Math.max(20, width - x2 - 4)),
                b -> toggleFileDropdown());
    }

    private int addDivider(int x, int rowY) {
        int divX = x + 3;
        toolbarDividers.add(new int[]{divX, rowY + 3, 14});
        return divX + 2 + 3;
    }

    private Button addToolbarButton(int x, int y, int width, Button.OnPress onPress) {
        return addRenderableWidget(Button.builder(Component.empty(), onPress)
                .bounds(x, y, width, BTN_H)
                .build());
    }

    private EditBox createTargetBox(int x, int y, int width, int height) {
        EditBox box = new EditBox(font, x, y, width, height,
                Component.translatable("screen.mekaflow.hint.qty"));
        box.setMaxLength(32);
        box.setHint(Component.translatable("screen.mekaflow.hint.qty"));
        box.setValue(session.targetQuantity().toExactString());
        box.setTextColor(TEXT_VALID);
        addRenderableWidget(box);
        return box;
    }

    private EditBox createSearchBox(int x, int y, int width, int height) {
        EditBox box = new EditBox(font, x, y, width, height,
                Component.translatable("screen.mekaflow.hint.search"));
        box.setMaxLength(128);
        box.setHint(Component.translatable("screen.mekaflow.hint.search"));
        box.setValue(session.searchQuery());
        box.setResponder(session::setSearchQuery);
        addRenderableWidget(box);
        return box;
    }

    private int maxLabelWidth(String... keys) {
        int max = 0;
        for (String key : keys) {
            max = Math.max(max, font.width(tr(key)));
        }
        return max;
    }

    private int calcButtonWidth(boolean shortLabel) {
        int labelW = maxLabelWidth(shortLabel ? "screen.mekaflow.mode.batch_short" : "screen.mekaflow.mode.batch",
                "screen.mekaflow.mode.per_sec", "screen.mekaflow.mode.per_min");
        return Math.max(shortLabel ? 40 : 56, labelW + 12);
    }

    private int presetButtonWidth(boolean shortLabel) {
        if (shortLabel) {
            return Math.max(26, font.width(tr("screen.mekaflow.preset.short")) + 10);
        }
        int labelW = font.width(tr("screen.mekaflow.preset.custom"));
        for (String key : UPGRADE_PRESET_KEYS) {
            labelW = Math.max(labelW, font.width(tr(key)));
        }
        return Math.max(52, labelW + 12);
    }

    private int patternButtonWidth(boolean shortLabel) {
        int labelW = 0;
        for (RecipeTierPolicy policy : RecipeTierPolicy.values()) {
            labelW = Math.max(labelW, font.width(patternLabel(policy, shortLabel)));
        }
        return shortLabel ? Math.max(26, labelW + 10) : Math.max(52, labelW + 12);
    }

    private int computeSummaryButtonWidth(boolean compact) {
        String label = tr(compact ? "screen.mekaflow.summary.button_short" : "screen.mekaflow.summary.button");
        int badgeReserve = 24;
        return Math.max(compact ? 64 : 88, 20 + font.width(label) + badgeReserve + 6);
    }

    // --- Rendering --------------------------------------------------------------------------

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // The opaque canvas & vanilla panels cover the entire screen. Skipping vanilla 1.21.1's
        // fullscreen Gaussian blur shader eliminates a major per-frame GPU bottleneck.
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (session.consumeFitPending()) {
            fitToChart();
        }
        ChartLayout layout = session.layout();
        frameMinimapRect = layout == null ? null : ChartCanvasRenderer.computeMinimapRect(
                layout, viewport(), canvasX(), canvasY(), canvasWidth(), canvasHeight(),
                inspector.overlayWidthFor(width));
        if (layout != null) {
            layoutMachineStrip(frameMinimapRect);
        }

        boolean modalBlocksCanvas = summaryModal.isOpen() || activeDropdown != null;
        if (!modalBlocksCanvas) {
            updateHoveredNode(mouseX, mouseY);
        } else {
            hoveredNodeId = null;
            hoveredMachineIcon = false;
        }

        // 1. Canvas (background, world graph, L1 screen labels, frame, minimap)
        renderCanvas(graphics);

        // GuiGraphics#renderItem draws icons at z>=150 and GUI fills are depth-tested, so every
        // layer that can sit over item icons is lifted above them (see Z_* constants).
        graphics.pose().pushPose();
        graphics.pose().translate(0.0f, 0.0f, Z_PANELS);
        if (layout != null) {
            ChartCanvasRenderer.renderMinimap(graphics, session.graph(), layout, viewport(),
                    frameMinimapRect, canvasWidth(), canvasHeight());
            machineStrip.render(graphics, font, modalBlocksCanvas ? -1 : mouseX, modalBlocksCanvas ? -1 : mouseY);
        }

        // 2. Right-side inspector (tab or panel)
        inspector.render(graphics, width, canvasY(), canvasHeight(),
                modalBlocksCanvas ? -1 : mouseX, modalBlocksCanvas ? -1 : mouseY);
        graphics.pose().popPose();

        // 3. Vanilla stone toolbar + widgets + Materials button
        renderToolbar(graphics, modalBlocksCanvas ? -1 : mouseX, modalBlocksCanvas ? -1 : mouseY, partialTick);

        // 4. Toast notifications
        renderToast(graphics);

        // 5. Open dropdown menu (above toolbar and canvas)
        if (activeDropdown != null && !summaryModal.isOpen()) {
            renderDropdown(graphics, activeDropdown, mouseX, mouseY);
        }

        // 6. Summary modal (full-screen scrim + centered tabbed window)
        if (summaryModal.isOpen()) {
            graphics.pose().pushPose();
            graphics.pose().translate(0.0f, 0.0f, Z_MODAL);
            summaryModal.render(graphics, width, height, toolbarHeight, mouseX, mouseY);
            graphics.pose().popPose();
            return;
        }

        // 7. Tooltips (while a dropdown is open, only the hovered item's own description)
        if (activeDropdown == null) {
            renderTooltips(graphics, mouseX, mouseY);
        } else {
            renderDropdownTooltip(graphics, activeDropdown, mouseX, mouseY);
        }
    }

    private void renderToolbar(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        VanillaGuiStyle.drawPanel(graphics, 0, 0, width, toolbarHeight);
        for (int[] div : toolbarDividers) {
            VanillaGuiStyle.drawVDivider(graphics, div[0], div[1], div[2]);
        }
        if (targetLabelX >= 0) {
            graphics.drawString(font, tr("screen.mekaflow.label.target"),
                    targetLabelX, targetLabelY, VanillaGuiStyle.TEXT, false);
        }
        for (Renderable renderable : renderables) {
            renderable.render(graphics, mouseX, mouseY, partialTick);
        }
        renderSummaryButton(graphics, mouseX, mouseY);
    }

    private void renderSummaryButton(GuiGraphics graphics, int mouseX, int mouseY) {
        boolean hovered = inside(mouseX, mouseY, summaryBtnX, summaryBtnY, summaryBtnW, summaryBtnH);
        VanillaGuiStyle.ButtonState state = summaryModal.isOpen()
                ? VanillaGuiStyle.ButtonState.ACTIVE
                : (hovered ? VanillaGuiStyle.ButtonState.HOVER : VanillaGuiStyle.ButtonState.NORMAL);
        VanillaGuiStyle.drawBevelButtonBg(graphics, summaryBtnX, summaryBtnY, summaryBtnW, summaryBtnH, state);

        // Chest icon at full 16x16 (§3.1)
        ResourceIconRenderer.renderVanillaItem(graphics, Items.CHEST, summaryBtnX + 2, summaryBtnY + 2, 1.0f);

        // Count badge
        int rawCount = 0;
        FlowGraph graph = session.graph();
        if (graph != null) {
            rawCount = graph.summary().netRawMaterials().size();
        }
        boolean warnBadge = rawCount > 0 && session.stockDiffEnabled();
        String badgeText = rawCount > 0 ? (warnBadge ? "!" + rawCount : Integer.toString(rawCount)) : "";
        int badgeW = badgeText.isEmpty() ? 0 : font.width(badgeText) + 4;

        String label = tr(compactMode ? "screen.mekaflow.summary.button_short" : "screen.mekaflow.summary.button");
        int availLabelW = Math.max(12, summaryBtnW - 22 - (badgeW > 0 ? badgeW + 6 : 4));
        String fitted = VanillaGuiStyle.fit(font, label, availLabelW);
        int textColor = (hovered || summaryModal.isOpen())
                ? VanillaGuiStyle.TEXT_BTN_HOVER : VanillaGuiStyle.TEXT_BTN;
        graphics.drawString(font, fitted, summaryBtnX + 20, summaryBtnY + 6, textColor, true);

        if (!badgeText.isEmpty()) {
            int bx = summaryBtnX + summaryBtnW - badgeW - 4;
            int by = summaryBtnY + 5;
            VanillaGuiStyle.drawBadge(graphics, font, bx, by, badgeText,
                    warnBadge ? VanillaGuiStyle.BADGE_WARN_BG : VanillaGuiStyle.BADGE_BG,
                    warnBadge ? VanillaGuiStyle.BADGE_WARN_TEXT : VanillaGuiStyle.BADGE_TEXT);
        }
    }

    private void renderCanvas(GuiGraphics graphics) {
        int x = canvasX();
        int y = canvasY();
        int cw = canvasWidth();
        int ch = canvasHeight();
        if (cw <= 0 || ch <= 0) {
            return;
        }
        ChartCanvasRenderer.renderCanvasBackground(graphics, viewport(), x, y, cw, ch);

        FlowGraph graph = session.graph();
        ChartLayout layout = session.layout();
        if (graph == null || layout == null) {
            ChartCanvasRenderer.renderCanvasFrame(graphics, x, y, cw, ch);
            graphics.drawCenteredString(font, Component.translatable("screen.mekaflow.hint.empty"),
                    x + cw / 2, y + ch / 2 - 4, VanillaGuiStyle.TEXT_ON_DARK);
            return;
        }
        double zoom = viewport().zoom();
        graphics.enableScissor(x + 1, y + 1, x + cw - 1, y + ch - 1);
        graphics.pose().pushPose();
        graphics.pose().translate(x + viewport().offsetX(), y + viewport().offsetY(), 0.0d);
        graphics.pose().scale((float) zoom, (float) zoom, 1.0f);
        ChartCanvasRenderer.renderWorld(graphics, graph, layout,
                session.selectedNodeId(), hoveredNodeId, hoveredMachineIcon, session.searchQuery(),
                session.stockDiffEnabled(), zoom,
                viewport().screenToWorldX(0.0d),
                viewport().screenToWorldY(0.0d),
                viewport().screenToWorldX(cw),
                viewport().screenToWorldY(ch));
        graphics.pose().popPose();

        // Zoomed out: screen-space card contents (L1) or icon tiles (L2), pixel-aligned (§4.3)
        ChartCanvasRenderer.renderScreenSpaceNodes(graphics, graph, layout, viewport(),
                session.selectedNodeId(), hoveredNodeId, session.searchQuery(), x, y, cw, ch);
        graphics.disableScissor();

        ChartCanvasRenderer.renderCanvasFrame(graphics, x, y, cw, ch);
        renderIndexHint(graphics, x, y, cw);
    }

    private void renderIndexHint(GuiGraphics graphics, int x, int y, int canvasWidth) {
        String hint = null;
        if (UnifiedRecipeCollector.isBuilding()) {
            hint = tr("screen.mekaflow.hint.building");
        } else if (UnifiedRecipeCollector.recipeCount() == 0) {
            hint = tr("screen.mekaflow.hint.no_recipes");
        }
        if (hint != null && canvasWidth > 40) {
            graphics.drawString(font, VanillaGuiStyle.fit(font, hint, canvasWidth - 16),
                    x + 8, y + 8, VanillaGuiStyle.BADGE_TEXT, true);
        }
    }

    private void renderDropdown(GuiGraphics graphics, OpenDropdown dropdown, int mouseX, int mouseY) {
        graphics.pose().pushPose();
        graphics.pose().translate(0.0f, 0.0f, Z_POPUP);
        VanillaGuiStyle.drawPanel(graphics, dropdown.x, dropdown.y, dropdown.width, dropdown.height);
        int checkIndent = font.width("✔ ");
        int iy = dropdown.y + 3;
        for (DropdownItem item : dropdown.items) {
            boolean hovered = inside(mouseX, mouseY, dropdown.x + 2, iy, dropdown.width - 4, 14);
            if (hovered) {
                graphics.fill(dropdown.x + 2, iy, dropdown.x + dropdown.width - 2, iy + 14,
                        VanillaGuiStyle.DROPDOWN_HOVER);
            }
            // Unchecked items are indented by the exact width of "\u2714 " so labels line up (\u00a72.5).
            int labelX = dropdown.x + 6 + checkIndent;
            if (item.checked) {
                graphics.drawString(font, "\u2714", dropdown.x + 6, iy + 3, VanillaGuiStyle.TEXT, false);
            }
            graphics.drawString(font, item.label, labelX, iy + 3,
                    item.enabled ? VanillaGuiStyle.TEXT : VanillaGuiStyle.TEXT_DISABLED, false);
            iy += 14;
        }
        graphics.pose().popPose();
    }

    private void renderDropdownTooltip(GuiGraphics graphics, OpenDropdown dropdown, int mouseX, int mouseY) {
        if (!inside(mouseX, mouseY, dropdown.x, dropdown.y + 3, dropdown.width, dropdown.items.size() * 14)) {
            return;
        }
        int idx = (mouseY - (dropdown.y + 3)) / 14;
        if (idx < 0 || idx >= dropdown.items.size() || dropdown.items.get(idx).tooltip == null) {
            return;
        }
        // Above the dropdown panel (Z_POPUP); the tooltip adds its own z on top.
        graphics.pose().pushPose();
        graphics.pose().translate(0.0f, 0.0f, Z_POPUP);
        graphics.renderComponentTooltip(font, dropdown.items.get(idx).tooltip, mouseX, mouseY);
        graphics.pose().popPose();
    }

    private void renderToast(GuiGraphics graphics) {
        long now = System.currentTimeMillis();
        List<ChartExportController.Toast> toasts = exportController.activeToasts(now);
        if (toasts.isEmpty()) {
            return;
        }
        // §5.2: bottom-centre of the canvas, 8px up, newest at the bottom and older ones stacked above.
        int cw = Math.max(120, canvasWidth());
        int ty = height - 8 - 20;
        graphics.pose().pushPose();
        graphics.pose().translate(0.0f, 0.0f, Z_POPUP);
        for (int i = toasts.size() - 1; i >= 0 && ty >= toolbarHeight + 2; i--) {
            ChartExportController.Toast toast = toasts.get(i);
            float alpha = toast.alpha(now);
            int boxW = clamp(font.width(toast.message()) + 28, 120, Math.max(120, cw - 40));
            int tx = canvasX() + (cw - boxW) / 2;
            if (alpha < 1.0f) {
                graphics.setColor(1.0f, 1.0f, 1.0f, alpha);
            }
            VanillaGuiStyle.drawPanel(graphics, tx, ty, boxW, 20);
            graphics.fill(tx + 2, ty + 2, tx + 5, ty + 18, toast.kind().stripeColor());
            graphics.drawString(font, VanillaGuiStyle.fit(font, toast.message(), boxW - 14),
                    tx + 8, ty + 6, VanillaGuiStyle.TEXT, false);
            if (alpha < 1.0f) {
                graphics.setColor(1.0f, 1.0f, 1.0f, 1.0f);
            }
            ty -= 22;
        }
        graphics.pose().popPose();
    }

    private void renderTooltips(GuiGraphics graphics, int mouseX, int mouseY) {
        List<Component> toolbarTooltip = toolbarTooltipAt(mouseX, mouseY);
        if (toolbarTooltip != null) {
            graphics.renderComponentTooltip(font, toolbarTooltip, mouseX, mouseY);
            return;
        }
        Component tabTooltip = inspector.tabTooltip(mouseX, mouseY);
        if (tabTooltip != null) {
            graphics.renderComponentTooltip(font, List.of(tabTooltip), mouseX, mouseY);
            return;
        }
        List<Component> recipeTooltip = inspector.hoveredRecipeTooltip();
        if (recipeTooltip != null) {
            graphics.renderComponentTooltip(font, recipeTooltip, mouseX, mouseY);
            return;
        }
        if (session.layout() != null && machineStrip.isOver(mouseX, mouseY)) {
            List<Component> stripTooltip = machineStrip.tooltipAt(mouseX, mouseY);
            if (stripTooltip != null) {
                graphics.renderComponentTooltip(font, stripTooltip, mouseX, mouseY);
            }
            return;
        }
        if (hoveredNodeId != null && isInCanvas(mouseX, mouseY) && session.graph() != null) {
            FlowGraph graph = session.graph();
            Language language = Language.getInstance();
            if (graph != cachedTooltipGraph
                    || !Objects.equals(hoveredNodeId, cachedTooltipNodeId)
                    || hoveredMachineIcon != cachedTooltipMachine
                    || language != cachedTooltipLanguage) {
                FlowNode node = graph.nodes().get(hoveredNodeId);
                cachedTooltipGraph = graph;
                cachedTooltipNodeId = hoveredNodeId;
                cachedTooltipMachine = hoveredMachineIcon;
                cachedTooltipLanguage = language;
                cachedTooltipLines = node == null ? null : buildTooltipFor(node, hoveredMachineIcon);
            }
            if (cachedTooltipLines != null) {
                graphics.renderComponentTooltip(font, cachedTooltipLines, mouseX, mouseY);
            }
        }
    }

    private List<Component> buildTooltipFor(FlowNode node, boolean machineIcon) {
        if (machineIcon && node.recipe() != null) {
            ResourceKey machineKey = MachineResourceResolver.resolveForNode(node);
            String machineName = machineKey != null
                    ? machineKey.displayName()
                    : node.recipe().machineDisplayName();
            return List.of(
                    Component.translatable("screen.mekaflow.node.tooltip.machine_icon", machineName)
                            .withStyle(ChatFormatting.GOLD),
                    Component.translatable("screen.mekaflow.node.tooltip.machine_icon_hint")
                            .withStyle(ChatFormatting.GRAY)
            );
        }
        return buildNodeTooltip(node);
    }

    @Nullable
    private List<Component> toolbarTooltipAt(int mouseX, int mouseY) {
        if (mouseY >= toolbarHeight) {
            return null;
        }
        if (inside(mouseX, mouseY, summaryBtnX, summaryBtnY, summaryBtnW, summaryBtnH)) {
            return List.of(Component.translatable("screen.mekaflow.summary.button_tooltip"));
        }
        if (isOver(backButton, mouseX, mouseY)) {
            return List.of(Component.translatable("screen.mekaflow.tooltip.back"));
        }
        if (isOver(directionButton, mouseX, mouseY)) {
            return cycleTooltip("screen.mekaflow.tooltip.direction");
        }
        if (isOver(calculationButton, mouseX, mouseY)) {
            return cycleTooltip("screen.mekaflow.tooltip.calculation");
        }
        if (isOver(graphModeButton, mouseX, mouseY)) {
            return cycleTooltip("screen.mekaflow.tooltip.graph_mode");
        }
        if (isOver(layoutButton, mouseX, mouseY)) {
            return cycleTooltip("screen.mekaflow.tooltip.layout");
        }
        if (isOver(viewMenuButton, mouseX, mouseY)) {
            return List.of(Component.translatable("screen.mekaflow.tooltip.view_menu"));
        }
        if (isOver(fitButton, mouseX, mouseY)) {
            return List.of(Component.translatable("screen.mekaflow.tooltip.fit"));
        }
        if (isOver(patternButton, mouseX, mouseY)) {
            return patternTooltip();
        }
        if (isOver(stockButton, mouseX, mouseY)) {
            if (!meAvailable) {
                return List.of(Component.translatable("screen.mekaflow.tooltip.stock"),
                        Component.translatable("screen.mekaflow.tooltip.stock_no_me").withStyle(ChatFormatting.GRAY));
            }
            return cycleTooltip("screen.mekaflow.tooltip.stock");
        }
        if (isUnder(refreshButton, mouseX, mouseY)) {
            // Disabled buttons report no mouse-over, so the reason is shown from the bounds.
            return meAvailable
                    ? List.of(Component.translatable("screen.mekaflow.tooltip.me_sync"))
                    : List.of(Component.translatable("screen.mekaflow.tooltip.me_sync"),
                    Component.translatable("screen.mekaflow.me_unavailable").withStyle(ChatFormatting.RED));
        }
        if (isOver(meMenuButton, mouseX, mouseY)) {
            if (!meAvailable) {
                return List.of(Component.translatable("screen.mekaflow.tooltip.me_menu"),
                        Component.translatable("screen.mekaflow.me_unavailable").withStyle(ChatFormatting.RED));
            }
            return List.of(Component.translatable("screen.mekaflow.tooltip.me_menu"));
        }
        if (isOver(presetButton, mouseX, mouseY)) {
            return List.of(
                    Component.translatable("screen.mekaflow.tooltip.preset"),
                    Component.literal(presetLabel()).withStyle(ChatFormatting.YELLOW),
                    Component.translatable("screen.mekaflow.tooltip.cycle_hint").withStyle(ChatFormatting.GRAY)
            );
        }
        if (isOver(fileMenuButton, mouseX, mouseY)) {
            return List.of(Component.translatable("screen.mekaflow.tooltip.file_menu"));
        }
        return null;
    }

    private List<Component> cycleTooltip(String descriptionKey) {
        return List.of(
                Component.translatable(descriptionKey),
                Component.translatable("screen.mekaflow.tooltip.cycle_hint").withStyle(ChatFormatting.GRAY)
        );
    }

    private List<Component> buildNodeTooltip(FlowNode node) {
        List<Component> lines = new ArrayList<>(5);
        ResourceKey resource = node.primaryResource();
        lines.add(Component.literal(resource.displayName()).withStyle(ChatFormatting.AQUA));
        lines.add(Component.translatable("screen.mekaflow.node.tooltip.need",
                MachineResourceResolver.formatAmount(resource, node.netRequired()))
                .withStyle(ChatFormatting.WHITE));
        if (node.stockAllocated().isPositive()) {
            lines.add(Component.translatable("screen.mekaflow.node.tooltip.me",
                    MachineResourceResolver.formatAmount(resource, node.stockAllocated()))
                    .withStyle(ChatFormatting.GREEN));
        }
        if (node.kind() == NodeKind.PRODUCTION && node.recipe() != null) {
            lines.add(Component.translatable("screen.mekaflow.node.tooltip.machine",
                    node.recipe().machineDisplayName(),
                    MachineResourceResolver.tierName(node.appliedTier()),
                    node.machinesCeiling().toString()).withStyle(ChatFormatting.GOLD));
            lines.add(Component.translatable("screen.mekaflow.node.tooltip.cost",
                    QuantityFormatter.formatEnergyPerTick(node.activeFePerTick()),
                    QuantityFormatter.formatDurationTicks(node.nodeDurationTicks()))
                    .withStyle(ChatFormatting.GRAY));
            lines.add(Component.translatable("screen.mekaflow.node.tooltip.actions")
                    .withStyle(ChatFormatting.DARK_GRAY));
        } else {
            lines.add(Component.translatable("screen.mekaflow.node.tooltip.actions_raw")
                    .withStyle(ChatFormatting.DARK_GRAY));
        }
        return lines;
    }

    // --- Input handling ---------------------------------------------------------------------

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (getFocused() == targetBox && !targetBox.isMouseOver(mouseX, mouseY)) {
            applyTargetQuantity();
        }
        // 1. Summary modal consumes all input while open
        if (summaryModal.isOpen()) {
            return summaryModal.mouseClicked(mouseX, mouseY, button);
        }
        // 2. Open dropdown consumes input
        if (activeDropdown != null) {
            return handleDropdownClick(mouseX, mouseY, button);
        }
        // 3. Materials toolbar button
        if (button == 0 && inside(mouseX, mouseY, summaryBtnX, summaryBtnY, summaryBtnW, summaryBtnH)) {
            playClickSound();
            inspector.clearFocus();
            setFocused(null);
            summaryModal.toggle();
            return true;
        }
        // 4. Right-click reverse cycling on toolbar buttons
        if (button == 1 && handleToolbarRightClick(mouseX, mouseY)) {
            setFocused(null);
            return true;
        }
        // 5. Right-side inspector panel / tab
        if (inspector.mouseClicked(mouseX, mouseY, button)) {
            setFocused(null);
            return true;
        }
        // 6. Standard toolbar widgets (Button, EditBox)
        if (super.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        setFocused(null);

        // 7. Machine strip (consumes every click over it, like the minimap)
        if (isOverMachineStrip(mouseX, mouseY)) {
            return machineStrip.mouseClicked(mouseX, mouseY, button);
        }

        // 8. Minimap click-to-pan
        if (button == 0 && tryPanMinimap(mouseX, mouseY)) {
            draggingMinimap = true;
            return true;
        }
        if (isOverMinimap(mouseX, mouseY)) {
            // Swallow other buttons so nodes hidden under the minimap are not toggled.
            return true;
        }

        if (!isInCanvas(mouseX, mouseY)) {
            return false;
        }
        NodeLayout nodeLayout = nodeAt(mouseX, mouseY);
        FlowGraph graph = session.graph();
        if (button == 0) {
            if (nodeLayout != null && graph != null) {
                FlowNode node = graph.nodes().get(nodeLayout.nodeId());
                double worldX = viewport().screenToWorldX(mouseX - canvasX());
                double worldY = viewport().screenToWorldY(mouseY - canvasY());
                if (ChartCanvasRenderer.isTruncateBadgeHit(nodeLayout, node, worldX, worldY, viewport().zoom())) {
                    playClickSound();
                    session.increaseMaxDepth(2);
                    return true;
                }
                if (ChartCanvasRenderer.isMachineIconHit(nodeLayout, node, worldX, worldY, viewport().zoom())) {
                    ResourceKey machineKey = MachineResourceResolver.resolveForNode(node);
                    if (machineKey != null) {
                        playClickSound();
                        if (!ViewerNavigationBridge.showRecipes(machineKey)) {
                            exportController.status(tr("screen.mekaflow.status.no_machine_recipe"));
                        }
                        return true;
                    }
                }
                session.setSelectedNodeId(nodeLayout.nodeId());
                if (width >= 560 && inspector.isCollapsed()) {
                    inspector.setCollapsed(false);
                    // The canvas just shrank by the panel width: keep the clicked node visible.
                    if (viewport().worldToScreenX(nodeLayout.right()) > canvasWidth()) {
                        viewport().centerOn(nodeLayout, canvasWidth(), canvasHeight());
                    }
                }
                return true;
            }
            draggingCanvas = true;
            lastMouseX = mouseX;
            lastMouseY = mouseY;
            return true;
        }
        if (button == 1 && nodeLayout != null && graph != null) {
            FlowNode node = graph.nodes().get(nodeLayout.nodeId());
            if (node != null) {
                double worldX = viewport().screenToWorldX(mouseX - canvasX());
                double worldY = viewport().screenToWorldY(mouseY - canvasY());
                if (ChartCanvasRenderer.isMachineIconHit(nodeLayout, node, worldX, worldY, viewport().zoom())) {
                    ResourceKey machineKey = MachineResourceResolver.resolveForNode(node);
                    if (machineKey != null) {
                        playClickSound();
                        session.navigateTo(machineKey, ChartDirection.UPSTREAM);
                        onChartNavigated();
                        return true;
                    }
                }
                if (session.toggleStopNode(node)) {
                    playClickSound();
                }
                return true;
            }
        }
        return false;
    }

    private boolean handleDropdownClick(double mouseX, double mouseY, int button) {
        OpenDropdown dd = activeDropdown;
        activeDropdown = null;
        if (dd == null) {
            return false;
        }
        if (button == 0 && inside(mouseX, mouseY, dd.x, dd.y, dd.width, dd.height)) {
            // Clicks on the frame / 3px top padding must not trigger the first item.
            int idx = (int) Math.floor((mouseY - (dd.y + 3)) / 14.0d);
            if (mouseY >= dd.y + 3 && idx >= 0 && idx < dd.items.size() && dd.items.get(idx).enabled) {
                playClickSound();
                dd.items.get(idx).action.run();
            }
        }
        return true;
    }

    private boolean handleToolbarRightClick(double mouseX, double mouseY) {
        if (mouseY >= toolbarHeight) {
            return false;
        }
        if (isOver(directionButton, mouseX, mouseY)) {
            playClickSound();
            cycleDirection(-1);
            return true;
        }
        if (isOver(calculationButton, mouseX, mouseY)) {
            playClickSound();
            cycleCalculationMode(-1);
            return true;
        }
        if (isOver(graphModeButton, mouseX, mouseY)) {
            playClickSound();
            cycleGraphMode();
            return true;
        }
        if (isOver(layoutButton, mouseX, mouseY)) {
            playClickSound();
            toggleLayoutDirection();
            return true;
        }
        if (isOver(stockButton, mouseX, mouseY)) {
            playClickSound();
            toggleStockDiff();
            return true;
        }
        if (isOver(presetButton, mouseX, mouseY)) {
            playClickSound();
            cycleUpgradePreset(-1);
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        draggingCanvas = false;
        draggingMinimap = false;
        if (summaryModal.mouseReleased(button)) {
            return true;
        }
        if (inspector.mouseReleased()) {
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (summaryModal.isOpen()) {
            return summaryModal.mouseDragged(mouseX, mouseY, button);
        }
        if (activeDropdown != null) {
            return true;
        }
        if (inspector.mouseDragged(mouseX, mouseY, button)) {
            return true;
        }
        if (draggingMinimap && button == 0) {
            tryPanMinimap(mouseX, mouseY);
            return true;
        }
        if (draggingCanvas && button == 0) {
            viewport().panBy(mouseX - lastMouseX, mouseY - lastMouseY);
            lastMouseX = mouseX;
            lastMouseY = mouseY;
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (summaryModal.isOpen()) {
            return summaryModal.mouseScrolled(mouseX, mouseY, scrollY);
        }
        if (activeDropdown != null) {
            return true;
        }
        if (inspector.mouseScrolled(mouseX, mouseY, scrollY)) {
            return true;
        }
        if (isOverMinimap(mouseX, mouseY) || isOverMachineStrip(mouseX, mouseY)) {
            return true;
        }
        if (isInCanvas(mouseX, mouseY)) {
            viewport().zoomAt(mouseX - canvasX(), mouseY - canvasY(), scrollY);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // ESC priority: dropdown -> modal -> EditBox focus -> overlay inspector -> close screen
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (activeDropdown != null) {
                activeDropdown = null;
                return true;
            }
            if (summaryModal.isOpen()) {
                playClickSound();
                summaryModal.close();
                return true;
            }
            if (inspector.hasFocusedEditor()) {
                inspector.clearFocus();
                return true;
            }
            if (getFocused() instanceof EditBox box) {
                if (box == targetBox) {
                    applyTargetQuantity();
                }
                setFocused(null);
                return true;
            }
            if (!inspector.isCollapsed() && width < 560) {
                inspector.setCollapsed(true);
                return true;
            }
            onClose();
            return true;
        }

        if (summaryModal.isOpen()) {
            return summaryModal.keyPressed(keyCode, scanCode, modifiers);
        }
        if (inspector.keyPressed(keyCode, scanCode, modifiers)) {
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_F && Screen.hasControlDown()) {
            focusSearch();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            if (getFocused() == targetBox) {
                applyTargetQuantity();
                return true;
            }
            if (getFocused() == searchBox) {
                centerOnFirstMatch();
                return true;
            }
        }
        if (!inspector.hasFocusedEditor() && !(getFocused() instanceof EditBox)) {
            if (keyCode == GLFW.GLFW_KEY_B) {
                playClickSound();
                activeDropdown = null;
                summaryModal.toggle();
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_BACKSPACE && session.canNavigateBack()) {
                onNavigateBack();
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_M || (keyCode == GLFW.GLFW_KEY_R && Screen.hasShiftDown())) {
                navigateHoveredMachine();
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_R) {
                navigateHovered(true);
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_U) {
                navigateHovered(false);
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        if (minecraft != null) {
            minecraft.setScreen(parentScreen);
        }
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        if (summaryModal.isOpen()) {
            return true;
        }
        if (inspector.charTyped(codePoint, modifiers)) {
            return true;
        }
        return super.charTyped(codePoint, modifiers);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // --- Dropdown builders ------------------------------------------------------------------

    private void toggleFileDropdown() {
        if (activeDropdown != null && "file".equals(activeDropdown.id)) {
            activeDropdown = null;
            return;
        }
        List<DropdownItem> items = List.of(
                new DropdownItem(tr("screen.mekaflow.menu.json_save"), false, this::onExportRequested),
                new DropdownItem(tr("screen.mekaflow.menu.json_load"), false, this::onImportRequested),
                new DropdownItem(tr("screen.mekaflow.menu.svg_export"), false, this::onSvgRequested),
                new DropdownItem(tr("screen.mekaflow.menu.png_export"), false, this::onPngRequested)
        );
        openDropdown("file", fileMenuButton, items);
    }

    private void toggleViewDropdown() {
        if (activeDropdown != null && "view".equals(activeDropdown.id)) {
            activeDropdown = null;
            return;
        }
        List<DropdownItem> items = List.of(
                new DropdownItem(tr("screen.mekaflow.graph.dag"),
                        session.graphMode() == GraphMode.DAG_MERGED,
                        () -> {
                            session.setGraphMode(GraphMode.DAG_MERGED);
                            updateButtonLabels();
                        }),
                new DropdownItem(tr("screen.mekaflow.graph.tree"),
                        session.graphMode() == GraphMode.TREE_EXPANDED,
                        () -> {
                            session.setGraphMode(GraphMode.TREE_EXPANDED);
                            updateButtonLabels();
                        }),
                new DropdownItem(tr("screen.mekaflow.layout.lr"),
                        session.layoutDirection() == LayoutDirection.LEFT_TO_RIGHT,
                        () -> {
                            session.setLayoutDirection(LayoutDirection.LEFT_TO_RIGHT);
                            updateButtonLabels();
                            fitToChart();
                        }),
                new DropdownItem(tr("screen.mekaflow.layout.tb"),
                        session.layoutDirection() == LayoutDirection.TOP_TO_BOTTOM,
                        () -> {
                            session.setLayoutDirection(LayoutDirection.TOP_TO_BOTTOM);
                            updateButtonLabels();
                            fitToChart();
                        })
        );
        openDropdown("view", viewMenuButton, items);
    }

    private void toggleMeDropdown() {
        if (activeDropdown != null && "me".equals(activeDropdown.id)) {
            activeDropdown = null;
            return;
        }
        List<DropdownItem> items = List.of(
                new DropdownItem(stockLabel(), session.stockDiffEnabled(), this::toggleStockDiff),
                new DropdownItem(tr("screen.mekaflow.button.me_sync"), false, session::requestMeStock, meAvailable)
        );
        openDropdown("me", meMenuButton, items);
    }

    private void togglePatternDropdown() {
        if (activeDropdown != null && "pattern".equals(activeDropdown.id)) {
            activeDropdown = null;
            return;
        }
        RecipeTierPolicy current = session.recipeTierPolicy();
        int tipW = patternTooltipWidth();
        List<DropdownItem> items = new ArrayList<>();
        for (RecipeTierPolicy policy : RecipeTierPolicy.values()) {
            List<Component> tip = new ArrayList<>();
            VanillaGuiStyle.addWrapped(font, tip, patternDescription(policy), tipW, ChatFormatting.WHITE);
            items.add(new DropdownItem(patternName(policy), policy == current,
                    () -> selectPattern(policy), true, List.copyOf(tip)));
        }
        openDropdown("pattern", patternButton, items);
    }

    private void selectPattern(RecipeTierPolicy policy) {
        if (policy == session.recipeTierPolicy()) {
            return;
        }
        session.setRecipeTierPolicy(policy);
        updateButtonLabels();
        exportController.status(Component.translatable("screen.mekaflow.status.pattern",
                patternName(policy)).getString());
    }

    private void openDropdown(String id, @Nullable Button anchor, List<DropdownItem> items) {
        if (anchor == null || items.isEmpty()) {
            return;
        }
        int maxW = 60;
        for (DropdownItem item : items) {
            maxW = Math.max(maxW, font.width("\u2714 " + item.label) + 16);
        }
        int dx = Math.min(anchor.getX(), Math.max(2, width - maxW - 2));
        int dy = anchor.getY() + anchor.getHeight() + 1;
        int dh = items.size() * 14 + 6;
        activeDropdown = new OpenDropdown(id, dx, dy, maxW, dh, items);
    }

    // --- Navigation & canvas helpers --------------------------------------------------------

    private boolean isOverMinimap(double mouseX, double mouseY) {
        ChartCanvasRenderer.MinimapRect rect = ChartCanvasRenderer.computeMinimapRect(
                session.layout(), viewport(), canvasX(), canvasY(), canvasWidth(), canvasHeight(),
                inspector.overlayWidthFor(width));
        return rect != null && rect.contains(mouseX, mouseY);
    }

    /** Fits the machine strip into the canvas, left of the minimap frame (3px) when there is one. */
    private void layoutMachineStrip(@Nullable ChartCanvasRenderer.MinimapRect rect) {
        int rightLimit = rect != null
                ? rect.x() - 3
                : canvasX() + canvasWidth() - inspector.overlayWidthFor(width);
        machineStrip.layout(canvasX(), canvasY(), canvasWidth(), canvasHeight(), rightLimit);
    }

    private void layoutMachineStrip() {
        ChartCanvasRenderer.MinimapRect rect = ChartCanvasRenderer.computeMinimapRect(
                session.layout(), viewport(), canvasX(), canvasY(), canvasWidth(), canvasHeight(),
                inspector.overlayWidthFor(width));
        layoutMachineStrip(rect);
    }

    private boolean isOverMachineStrip(double mouseX, double mouseY) {
        if (session.layout() == null) {
            return false;
        }
        layoutMachineStrip();
        return machineStrip.isOver(mouseX, mouseY);
    }

    private boolean tryPanMinimap(double mouseX, double mouseY) {
        ChartLayout layout = session.layout();
        ChartCanvasRenderer.MinimapRect rect = ChartCanvasRenderer.computeMinimapRect(
                layout, viewport(), canvasX(), canvasY(), canvasWidth(), canvasHeight(),
                inspector.overlayWidthFor(width));
        if (rect == null || !rect.contains(mouseX, mouseY)) {
            return false;
        }
        double worldX = rect.toWorldX(mouseX);
        double worldY = rect.toWorldY(mouseY);
        viewport().setOffset(
                canvasWidth() / 2.0d - worldX * viewport().zoom(),
                canvasHeight() / 2.0d - worldY * viewport().zoom());
        return true;
    }

    private void focusNodeOnCanvas(NodeLayout nodeLayout) {
        // Expand first so the node is centered in the canvas that remains beside the panel.
        if (width >= 560 && inspector.isCollapsed()) {
            inspector.setCollapsed(false);
        }
        viewport().centerOn(nodeLayout, canvasWidth(), canvasHeight());
    }

    private void updateHoveredNode(int mouseX, int mouseY) {
        boolean overMinimap = frameMinimapRect != null && frameMinimapRect.contains(mouseX, mouseY);
        boolean overStrip = session.layout() != null && machineStrip.isOver(mouseX, mouseY);
        if (inspector.isOver(mouseX, mouseY) || !isInCanvas(mouseX, mouseY) || overMinimap || overStrip) {
            hoveredNodeId = null;
            hoveredMachineIcon = false;
            return;
        }
        NodeLayout nodeLayout = nodeAt(mouseX, mouseY);
        if (nodeLayout == null || session.graph() == null) {
            hoveredNodeId = null;
            hoveredMachineIcon = false;
            return;
        }
        hoveredNodeId = nodeLayout.nodeId();
        FlowNode node = session.graph().nodes().get(hoveredNodeId);
        double worldX = viewport().screenToWorldX(mouseX - canvasX());
        double worldY = viewport().screenToWorldY(mouseY - canvasY());
        hoveredMachineIcon = node != null
                && ChartCanvasRenderer.isMachineIconHit(nodeLayout, node, worldX, worldY, viewport().zoom());
    }

    @Nullable
    private NodeLayout nodeAt(double mouseX, double mouseY) {
        ChartLayout layout = session.layout();
        if (layout == null || !isInCanvas(mouseX, mouseY)) {
            return null;
        }
        double worldX = viewport().screenToWorldX(mouseX - canvasX());
        double worldY = viewport().screenToWorldY(mouseY - canvasY());
        return ChartCanvasRenderer.findNodeAt(layout, worldX, worldY, viewport().zoom());
    }

    private void cycleDirection(int step) {
        ChartDirection[] values = {ChartDirection.UPSTREAM, ChartDirection.DOWNSTREAM, ChartDirection.BIDIRECTIONAL};
        int idx = switch (session.direction()) {
            case UPSTREAM -> 0;
            case DOWNSTREAM -> 1;
            case BIDIRECTIONAL -> 2;
        };
        session.setDirection(values[Math.floorMod(idx + step, values.length)]);
        updateButtonLabels();
    }

    private void cycleCalculationMode(int step) {
        CalculationMode[] values = {
                CalculationMode.BATCH,
                CalculationMode.THROUGHPUT_PER_SECOND,
                CalculationMode.THROUGHPUT_PER_MINUTE
        };
        int idx = switch (session.calculationMode()) {
            case BATCH -> 0;
            case THROUGHPUT_PER_SECOND -> 1;
            case THROUGHPUT_PER_MINUTE -> 2;
        };
        session.setCalculationMode(values[Math.floorMod(idx + step, values.length)]);
        updateButtonLabels();
    }

    private void cycleGraphMode() {
        GraphMode next = session.graphMode() == GraphMode.DAG_MERGED
                ? GraphMode.TREE_EXPANDED : GraphMode.DAG_MERGED;
        session.setGraphMode(next);
        updateButtonLabels();
    }

    private void toggleLayoutDirection() {
        LayoutDirection next = session.layoutDirection() == LayoutDirection.LEFT_TO_RIGHT
                ? LayoutDirection.TOP_TO_BOTTOM : LayoutDirection.LEFT_TO_RIGHT;
        session.setLayoutDirection(next);
        updateButtonLabels();
        fitToChart();
    }

    private void toggleStockDiff() {
        session.setStockDiffEnabled(!session.stockDiffEnabled());
        updateButtonLabels();
    }

    private void onNavigateBack() {
        if (session.navigateBack()) {
            onChartNavigated();
        }
    }

    private void onChartNavigated() {
        if (targetBox != null) {
            targetBox.setValue(session.targetQuantity().toExactString());
            targetBox.setTextColor(TEXT_VALID);
        }
        inspector.onGraphChanged();
        syncPresetIndexFromConfig();
        updateButtonLabels();
        fitToChart();
    }

    private void fitToChart() {
        ChartLayout layout = session.layout();
        if (layout != null) {
            viewport().fitToBounds(layout, canvasWidth(), canvasHeight());
        }
    }

    private void applyTargetQuantity() {
        try {
            BigRational quantity = BigRational.parse(targetBox.getValue());
            if (!quantity.isPositive()) {
                throw new IllegalArgumentException("Quantity must be positive");
            }
            session.setTargetQuantity(quantity);
            targetBox.setTextColor(TEXT_VALID);
        } catch (RuntimeException exception) {
            targetBox.setTextColor(TEXT_INVALID);
        }
    }

    private void focusSearch() {
        inspector.clearFocus();
        setFocused(searchBox);
        searchBox.setCursorPosition(searchBox.getValue().length());
    }

    private void centerOnFirstMatch() {
        ChartLayout layout = session.layout();
        FlowGraph graph = session.graph();
        String query = searchBox.getValue().trim().toLowerCase(Locale.ROOT);
        if (layout == null || graph == null || query.isEmpty()) {
            return;
        }
        for (NodeLayout nodeLayout : layout.nodes().values()) {
            FlowNode node = graph.nodes().get(nodeLayout.nodeId());
            if (node == null) {
                continue;
            }
            if (node.primaryResource().displayName().toLowerCase(Locale.ROOT).contains(query)
                    || node.primaryResource().id().toLowerCase(Locale.ROOT).contains(query)) {
                viewport().centerOn(nodeLayout, canvasWidth(), canvasHeight());
                session.setSelectedNodeId(nodeLayout.nodeId());
                return;
            }
        }
    }

    @Nullable
    private FlowNode hoveredOrSelectedNode() {
        FlowGraph graph = session.graph();
        FlowNode node = null;
        if (hoveredNodeId != null && graph != null) {
            node = graph.nodes().get(hoveredNodeId);
        }
        if (node == null) {
            node = session.selectedNode();
        }
        return node;
    }

    private void navigateHovered(boolean recipes) {
        FlowNode node = hoveredOrSelectedNode();
        if (node == null) {
            return;
        }
        if (recipes) {
            ViewerNavigationBridge.showRecipes(node.primaryResource());
        } else {
            ViewerNavigationBridge.showUses(node.primaryResource());
        }
    }

    private void navigateHoveredMachine() {
        FlowNode node = hoveredOrSelectedNode();
        ResourceKey machineKey = MachineResourceResolver.resolveForNode(node);
        if (machineKey == null || !ViewerNavigationBridge.showRecipes(machineKey)) {
            exportController.status(tr("screen.mekaflow.status.no_machine_recipe"));
        }
    }

    // --- Label formatting -------------------------------------------------------------------

    private void updateButtonLabels() {
        backButton.setMessage(Component.literal("\u2190"));
        backButton.active = session.canNavigateBack();
        directionButton.setMessage(Component.literal(directionLabel()));
        calculationButton.setMessage(Component.literal(calculationLabel(shortLabels)));
        if (graphModeButton != null) {
            graphModeButton.setMessage(Component.literal(graphModeLabel()));
        }
        if (layoutButton != null) {
            layoutButton.setMessage(Component.literal(layoutLabel()));
        }
        if (viewMenuButton != null) {
            viewMenuButton.setMessage(Component.translatable("screen.mekaflow.menu.view"));
        }
        fitButton.setMessage(Component.translatable("screen.mekaflow.button.fit"));
        if (stockButton != null) {
            stockButton.setMessage(Component.literal(stockLabel()));
        }
        if (refreshButton != null) {
            refreshButton.setMessage(Component.literal("\u21BB"));
            refreshButton.active = meAvailable;
        }
        if (meMenuButton != null) {
            meMenuButton.setMessage(Component.translatable("screen.mekaflow.menu.me"));
        }
        patternButton.setMessage(Component.literal(patternLabel(session.recipeTierPolicy(), patternShortLabel)));
        presetButton.setMessage(Component.literal(shortLabels ? tr("screen.mekaflow.preset.short") : presetLabel()));
        fileMenuButton.setMessage(Component.translatable(
                compactMode ? "screen.mekaflow.menu.compact" : "screen.mekaflow.menu.file"));
    }

    private String directionLabel() {
        return tr("screen.mekaflow.direction." + session.direction().name().toLowerCase(Locale.ROOT));
    }

    private String calculationLabel(boolean compact) {
        return switch (session.calculationMode()) {
            case BATCH -> tr(compact ? "screen.mekaflow.mode.batch_short" : "screen.mekaflow.mode.batch");
            case THROUGHPUT_PER_SECOND -> tr("screen.mekaflow.mode.per_sec");
            case THROUGHPUT_PER_MINUTE -> tr("screen.mekaflow.mode.per_min");
        };
    }

    private String graphModeLabel() {
        return tr(session.graphMode() == GraphMode.DAG_MERGED
                ? "screen.mekaflow.graph.dag" : "screen.mekaflow.graph.tree");
    }

    private String layoutLabel() {
        return tr(session.layoutDirection() == LayoutDirection.LEFT_TO_RIGHT
                ? "screen.mekaflow.layout.lr" : "screen.mekaflow.layout.tb");
    }

    private static String patternName(RecipeTierPolicy policy) {
        return tr("screen.mekaflow.pattern." + policy.name().toLowerCase(Locale.ROOT));
    }

    private static String patternDescription(RecipeTierPolicy policy) {
        return tr("screen.mekaflow.pattern." + policy.name().toLowerCase(Locale.ROOT) + ".desc");
    }

    private static String patternLabel(RecipeTierPolicy policy, boolean shortLabel) {
        return Component.translatable(shortLabel ? "screen.mekaflow.pattern.button_short"
                : "screen.mekaflow.pattern.button", patternName(policy)).getString();
    }

    private int patternTooltipWidth() {
        return clamp(width / 2, 160, 260);
    }

    /** Pattern button tooltip: what it does, the current pattern, and what every pattern means (§2.4 #8b). */
    private List<Component> patternTooltip() {
        int tipW = patternTooltipWidth();
        List<Component> lines = new ArrayList<>();
        VanillaGuiStyle.addWrapped(font, lines, tr("screen.mekaflow.tooltip.pattern"), tipW, ChatFormatting.WHITE);
        lines.add(Component.translatable("screen.mekaflow.tooltip.pattern_current",
                patternName(session.recipeTierPolicy())).withStyle(ChatFormatting.YELLOW));
        for (RecipeTierPolicy policy : RecipeTierPolicy.values()) {
            VanillaGuiStyle.addWrapped(font, lines, patternName(policy) + ": " + patternDescription(policy),
                    tipW, ChatFormatting.GRAY);
        }
        VanillaGuiStyle.addWrapped(font, lines, Component.translatable("screen.mekaflow.tooltip.pattern_advanced",
                MekaFlowNeoForge.liveIndex().advancedMachineThreshold()).getString(), tipW, ChatFormatting.DARK_GRAY);
        VanillaGuiStyle.addWrapped(font, lines, tr("screen.mekaflow.tooltip.pattern_pinned"), tipW,
                ChatFormatting.DARK_GRAY);
        return lines;
    }

    private String stockLabel() {
        return tr(session.stockDiffEnabled() ? "screen.mekaflow.stock.on" : "screen.mekaflow.stock.off");
    }

    private void syncPresetIndexFromConfig() {
        if (session.config() == null) {
            return;
        }
        Map<String, Integer> current = session.config().globalUpgradePreset();
        for (int i = 0; i < UPGRADE_PRESETS.size(); i++) {
            if (UPGRADE_PRESETS.get(i).equals(current)) {
                upgradePresetIndex = i;
                return;
            }
        }
    }

    private void onImportRequested() {
        if (!exportController.importJsonFromClipboard(session)) {
            return;
        }
        targetBox.setValue(session.targetQuantity().toExactString());
        targetBox.setTextColor(TEXT_VALID);
        searchBox.setValue(session.searchQuery());
        inspector.onGraphChanged();
        syncPresetIndexFromConfig();
        updateButtonLabels();
        fitToChart();
    }

    private void onSvgRequested() {
        exportController.exportSvg(session.graph(), session.layout());
    }

    private void onPngRequested() {
        double scale = Screen.hasShiftDown() ? 2.0d : 1.0d;
        exportController.exportPng(session.graph(), session.layout(), scale);
    }

    private void cycleUpgradePreset(int step) {
        upgradePresetIndex = Math.floorMod(upgradePresetIndex + step, UPGRADE_PRESETS.size());
        session.setGlobalUpgradePreset(UPGRADE_PRESETS.get(upgradePresetIndex));
        updateButtonLabels();
        exportController.status(Component.translatable("screen.mekaflow.status.preset",
                presetLabel()).getString());
    }

    private String presetLabel() {
        if (session.config() == null) {
            return tr(UPGRADE_PRESET_KEYS.get(upgradePresetIndex));
        }
        int index = UPGRADE_PRESETS.indexOf(session.config().globalUpgradePreset());
        return tr(index >= 0 ? UPGRADE_PRESET_KEYS.get(index) : "screen.mekaflow.preset.custom");
    }

    protected void onExportRequested() {
        exportController.exportJson(session.graph(), session.layout(), Screen.hasShiftDown());
    }

    // --- Geometry & utility helpers ---------------------------------------------------------

    private boolean isInCanvas(double mouseX, double mouseY) {
        return mouseX >= canvasX() && mouseX < canvasX() + canvasWidth()
                && mouseY >= canvasY() && mouseY < canvasY() + canvasHeight();
    }

    public int canvasX() {
        return 0;
    }

    public int canvasY() {
        return toolbarHeight;
    }

    public int canvasWidth() {
        return Math.max(0, width - inspector.pushedWidthFor(width));
    }

    public int canvasHeight() {
        return Math.max(0, height - toolbarHeight);
    }

    private void playClickSound() {
        if (minecraft != null) {
            minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
        }
    }

    private static boolean isOver(@Nullable Button button, double mouseX, double mouseY) {
        return button != null && button.visible && button.isMouseOver(mouseX, mouseY);
    }

    /**
     * Bounds test that also holds for disabled (inactive) buttons, for tooltips.
     */
    private static boolean isUnder(@Nullable Button button, double mouseX, double mouseY) {
        return button != null && button.visible
                && inside(mouseX, mouseY, button.getX(), button.getY(), button.getWidth(), button.getHeight());
    }

    private static boolean inside(double mouseX, double mouseY, int x, int y, int width, int height) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String tr(String key) {
        return Component.translatable(key).getString();
    }

    private record DropdownItem(String label, boolean checked, Runnable action, boolean enabled,
                                @Nullable List<Component> tooltip) {
        DropdownItem(String label, boolean checked, Runnable action, boolean enabled) {
            this(label, checked, action, enabled, null);
        }

        DropdownItem(String label, boolean checked, Runnable action) {
            this(label, checked, action, true, null);
        }
    }

    private record OpenDropdown(String id, int x, int y, int width, int height,
                                List<DropdownItem> items) {
    }
}
