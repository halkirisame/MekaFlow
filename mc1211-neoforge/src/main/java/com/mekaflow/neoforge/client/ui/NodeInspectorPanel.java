package com.mekaflow.neoforge.client.ui;

import com.mekaflow.core.graph.ChartDirection;
import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.graph.FlowNode;
import com.mekaflow.core.graph.NodeKind;
import com.mekaflow.core.graph.NodeOverride;
import com.mekaflow.core.index.RecipeCandidate;
import com.mekaflow.core.index.RecipeGraphIndex;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.math.QuantityFormatter;
import com.mekaflow.core.model.AccuracyLevel;
import com.mekaflow.core.model.MachineTier;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.core.model.ProcessSpec;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.UpgradeType;
import com.mekaflow.neoforge.MekaFlowNeoForge;
import com.mekaflow.neoforge.extract.ViewerNavigationBridge;
import com.mekaflow.neoforge.provider.JsonProfileProvider;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.sounds.SoundEvents;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.function.Consumer;

/**
 * Collapsible right-hand vanilla stone inspector panel for the selected chart node.
 *
 * <p>Starts collapsed as a protruding right-edge tab ({@code 14x44}). When expanded on screens
 * {@code >= 560px} wide it pushes the canvas; on narrower screens it overlays the canvas.</p>
 */
public final class NodeInspectorPanel {

    public static final int TAB_WIDTH = 14;
    public static final int TAB_HEIGHT = 44;
    public static final int TAB_TOP_OFFSET = 24;

    private static final int LINE_HEIGHT = 11;
    private static final int ROW_HEIGHT = 16;
    private static final int SMALL_BTN_H = 14;
    private static final int BTN_H = 20;
    private static final int RECIPE_ROW_HEIGHT = 20;
    /** Recipe-row tooltip wrap width. */
    private static final int RECIPE_TIP_W = 220;
    // Recipe class tags (§5.1): colour on the light row / on the dark selected row.
    private static final int TAG_STANDARD = 0xFF555555;
    private static final int TAG_STANDARD_SEL = 0xFFC0C0C0;
    private static final int TAG_ADVANCED = 0xFF9A5A00;
    private static final int TAG_ADVANCED_SEL = 0xFFFFB347;
    private static final int TAG_SHORTCUT = 0xFF1D5FA8;
    private static final int TAG_SHORTCUT_SEL = 0xFF8CC4FF;
    private static final int TAG_FEEDBACK = 0xFF7A3A9A;
    private static final int TAG_FEEDBACK_SEL = 0xFFD8A8F0;
    private static final int TAG_CONVERSION = 0xFFB02020;
    private static final int TAG_CONVERSION_SEL = 0xFFFF8A8A;
    private static final int MANUAL_LABEL_W = 42;
    /** Width of {@code [-] count [+] [max]} in the upgrade rows. */
    private static final int UPGRADE_CONTROLS_W = 14 + 24 + 14 + 24 + 6;

    private final ChartSessionState session;
    private final Font font;
    private final EditBox ticksBox;
    private final EditBox feBox;
    private final List<Hotspot> hotspots = new ArrayList<>();

    private Consumer<String> statusSink = message -> {
    };
    private Runnable onChartNavigated = () -> {
    };

    private boolean collapsed = true;
    private int scroll;
    private int maxScroll;
    private boolean draggingScrollbar;
    private int scrollGrabOffset;
    private int thumbH = 15;
    private int thumbOffset;
    @Nullable
    private TextCache textCache;
    /** Tooltip of the recipe row under the cursor in the last render, or {@code null}. */
    @Nullable
    private List<Component> hoveredRecipeTooltip;

    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;
    private int tabX;
    private int tabY;
    private int clipTop;
    private int clipBottom;
    private int scrollBarX;

    private int ticksBoxX;
    private int ticksBoxY;
    private int feBoxX;
    private int feBoxY;
    private boolean ticksBoxVisible;
    private boolean feBoxVisible;
    private String syncedNodeKey = "";

    public NodeInspectorPanel(ChartSessionState session) {
        this.session = Objects.requireNonNull(session, "session");
        this.font = Minecraft.getInstance().font;
        this.ticksBox = new EditBox(font, 0, 0, 80, ROW_HEIGHT,
                Component.translatable("screen.mekaflow.inspector.label.ticks"));
        this.ticksBox.setMaxLength(16);
        this.ticksBox.setHint(Component.translatable("screen.mekaflow.inspector.label.ticks"));
        this.ticksBox.setTextColor(0xFFE0E0E0);

        this.feBox = new EditBox(font, 0, 0, 80, ROW_HEIGHT,
                Component.translatable("screen.mekaflow.inspector.label.fe"));
        this.feBox.setMaxLength(16);
        this.feBox.setHint(Component.translatable("screen.mekaflow.inspector.label.fe"));
        this.feBox.setTextColor(0xFFE0E0E0);
    }

    public void setStatusSink(Consumer<String> statusSink) {
        this.statusSink = statusSink == null ? message -> {
        } : statusSink;
    }

    public void setOnChartNavigated(Runnable onChartNavigated) {
        this.onChartNavigated = onChartNavigated == null ? () -> {
        } : onChartNavigated;
    }

    public boolean isCollapsed() {
        return collapsed;
    }

    public void setCollapsed(boolean collapsed) {
        this.collapsed = collapsed;
        if (collapsed) {
            clearEditorFocus();
            draggingScrollbar = false;
        }
    }

    public void toggleCollapsed() {
        setCollapsed(!collapsed);
    }

    /**
     * Expanded width following the responsive formula {@code clamp(round(W * 0.28), 150, 200)}.
     */
    public int expandedWidthFor(int screenWidth) {
        return Math.max(150, Math.min(200, (int) Math.round(screenWidth * 0.28d)));
    }

    /**
     * Returns how much horizontal space the inspector pushes out of the canvas.
     */
    public int pushedWidthFor(int screenWidth) {
        return (!collapsed && screenWidth >= 560) ? expandedWidthFor(screenWidth) : 0;
    }

    /**
     * Returns the overlay width when expanded on narrow screens ({@code < 560px}).
     */
    public int overlayWidthFor(int screenWidth) {
        return (!collapsed && screenWidth < 560) ? expandedWidthFor(screenWidth) : 0;
    }

    public void clearFocus() {
        clearEditorFocus();
    }

    public boolean hasFocusedEditor() {
        return focusedEditor() != null;
    }

    public void onGraphChanged() {
        scroll = 0;
        maxScroll = 0;
        syncedNodeKey = "";
        clearEditorFocus();
    }

    public void render(GuiGraphics graphics, int screenWidth, int canvasY, int canvasHeight,
                       int mouseX, int mouseY) {
        hotspots.clear();
        hoveredRecipeTooltip = null;
        ticksBoxVisible = false;
        feBoxVisible = false;
        renderPanel(graphics, screenWidth, canvasY, canvasHeight, mouseX, mouseY);
        // An editor that scrolled out of view (or whose section is hidden) must not keep focus:
        // focusedEditor() ignores it, so its keys would otherwise reach the screen's shortcuts.
        if (!ticksBoxVisible && ticksBox.isFocused()) {
            ticksBox.setFocused(false);
        }
        if (!feBoxVisible && feBox.isFocused()) {
            feBox.setFocused(false);
        }
    }

    private void renderPanel(GuiGraphics graphics, int screenWidth, int canvasY, int canvasHeight,
                             int mouseX, int mouseY) {
        int expW = expandedWidthFor(screenWidth);
        panelY = canvasY;
        panelH = Math.max(0, canvasHeight);
        tabY = canvasY + Math.min(TAB_TOP_OFFSET, Math.max(4, panelH - TAB_HEIGHT - 4));

        FlowNode selected = session.selectedNode();

        if (collapsed) {
            panelW = 0;
            panelX = screenWidth;
            tabX = screenWidth - TAB_WIDTH;
            boolean tabHover = inside(mouseX, mouseY, tabX, tabY, TAB_WIDTH, TAB_HEIGHT);
            VanillaGuiStyle.drawRightSideTab(graphics, tabX, tabY, TAB_WIDTH, TAB_HEIGHT, tabHover);
            int arrowColor = selected == null ? VanillaGuiStyle.TEXT_DISABLED : VanillaGuiStyle.TEXT;
            graphics.drawString(font, "\u25C0", tabX + 4, tabY + (selected != null && screenWidth < 560 ? 6 : 18),
                    arrowColor, false);
            if (selected != null && screenWidth < 560) {
                ResourceIconRenderer.render(graphics, selected.primaryResource(), tabX + 2, tabY + 22, 0.625f);
            }
            addHotspot(tabX, tabY, TAB_WIDTH, TAB_HEIGHT, this::toggleCollapsed, null, false);
            return;
        }

        panelW = expW;
        panelX = screenWidth - panelW;
        tabX = panelX - TAB_WIDTH + 1;
        clipTop = panelY + 6;
        clipBottom = panelY + panelH - 6;

        // Protruding collapse tab attached to the left edge of the panel
        boolean tabHover = inside(mouseX, mouseY, tabX, tabY, TAB_WIDTH, TAB_HEIGHT);
        VanillaGuiStyle.drawRightSideTab(graphics, tabX, tabY, TAB_WIDTH, TAB_HEIGHT, tabHover);
        graphics.drawString(font, "\u25B6", tabX + 4, tabY + 18, VanillaGuiStyle.TEXT, false);
        addHotspot(tabX, tabY, TAB_WIDTH, TAB_HEIGHT, this::toggleCollapsed, null, false);

        if (selected == null) {
            VanillaGuiStyle.drawPanel(graphics, panelX, panelY, panelW, panelH);
            graphics.drawString(font, VanillaGuiStyle.fit(font, tr("screen.mekaflow.inspector.select_node"), panelW - 14),
                    panelX + 8, panelY + 10, VanillaGuiStyle.TEXT_SUB, false);
            return;
        }

        syncEditors(selected);
        scroll = Math.max(0, Math.min(scroll, maxScroll));
        scrollBarX = panelX + panelW - 10;

        int visibleHeight = Math.max(1, clipBottom - clipTop);
        boolean hasScrollbar = maxScroll > 0;
        int contentHeight = drawContent(graphics, selected, hasScrollbar, mouseX, mouseY);
        maxScroll = Math.max(0, contentHeight - visibleHeight + 4);
        scroll = Math.max(0, Math.min(scroll, maxScroll));

        if (maxScroll > 0) {
            int trackH = clipBottom - clipTop;
            thumbH = Math.max(15, Math.min(trackH - 2,
                    (int) Math.round((double) visibleHeight / Math.max(1, contentHeight) * (trackH - 2))));
            thumbOffset = (int) Math.round((double) scroll / maxScroll * Math.max(0, trackH - 2 - thumbH));
            boolean sbHover = draggingScrollbar || inside(mouseX, mouseY, scrollBarX, clipTop, 6, trackH);
            VanillaGuiStyle.drawScrollbar(graphics, scrollBarX, clipTop, trackH, thumbOffset, thumbH, sbHover);
        }
    }

    /**
     * Draws the expanded panel body and returns the total content height.
     */
    private int drawContent(GuiGraphics graphics, FlowNode selected, boolean hasScrollbar,
                            int mouseX, int mouseY) {
        VanillaGuiStyle.drawPanel(graphics, panelX, panelY, panelW, panelH);
        int contentX = panelX + 6;
        int contentWidth = panelW - 12 - (hasScrollbar ? 8 : 0);
        TextCache texts = textsFor(selected, contentWidth);

        graphics.enableScissor(panelX + 2, clipTop, panelX + panelW - 2, clipBottom);
        int cursor = clipTop - scroll;
        cursor = drawHeaderAndActions(graphics, selected, texts, contentX, cursor, contentWidth, mouseX, mouseY);
        if (!session.isViewingSnapshot()) {
            if (selected.recipe() != null && selected.kind() != NodeKind.DERIVATIVE) {
                cursor = drawMachineSection(graphics, selected, texts, contentX, cursor, contentWidth, mouseX, mouseY);
                cursor = drawUpgrades(graphics, selected, texts, contentX, cursor, contentWidth, mouseX, mouseY);
                cursor = drawManual(graphics, selected, texts, contentX, cursor, contentWidth, mouseX, mouseY);
            }
            cursor = drawToggles(graphics, selected, texts, contentX, cursor, contentWidth, mouseX, mouseY);
            cursor = drawRecipes(graphics, selected, texts, contentX, cursor, contentWidth, mouseX, mouseY);
        } else {
            graphics.drawString(font,
                    VanillaGuiStyle.fit(font, "Snapshot view (read-only)", contentWidth),
                    contentX, cursor + 4, VanillaGuiStyle.TEXT_SUB, false);
            cursor += 18;
        }
        graphics.disableScissor();
        return (cursor + scroll) - clipTop;
    }

    /**
     * Tooltip for the expand / collapse tab, or {@code null} when the cursor is not over it.
     */
    @Nullable
    public Component tabTooltip(double mouseX, double mouseY) {
        if (!inside(mouseX, mouseY, tabX, tabY, TAB_WIDTH, TAB_HEIGHT)) {
            return null;
        }
        return Component.translatable(collapsed
                ? "screen.mekaflow.inspector.expand" : "screen.mekaflow.inspector.collapse");
    }

    /**
     * Class / loop explanation of the alternative recipe under the cursor (as of the last render),
     * or {@code null}.
     */
    @Nullable
    public List<Component> hoveredRecipeTooltip() {
        return hoveredRecipeTooltip;
    }

    public boolean isOver(double mouseX, double mouseY) {
        if (inside(mouseX, mouseY, tabX, tabY, TAB_WIDTH, TAB_HEIGHT)) {
            return true;
        }
        return !collapsed && inside(mouseX, mouseY, panelX, panelY, panelW, panelH);
    }

    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        boolean inTab = inside(mouseX, mouseY, tabX, tabY, TAB_WIDTH, TAB_HEIGHT);
        boolean inPanel = !collapsed && inside(mouseX, mouseY, panelX, panelY, panelW, panelH);
        if (!inTab && !inPanel) {
            clearEditorFocus();
            return false;
        }
        if (button != 0 && button != 1) {
            return true;
        }
        if (button == 0 && !collapsed && maxScroll > 0
                && inside(mouseX, mouseY, scrollBarX - 1, clipTop, 8, clipBottom - clipTop)) {
            draggingScrollbar = true;
            int thumbTop = clipTop + 1 + thumbOffset;
            if (mouseY >= thumbTop && mouseY < thumbTop + thumbH) {
                // Grabbed the thumb: keep the grab point under the cursor while dragging.
                scrollGrabOffset = (int) mouseY - thumbTop;
            } else {
                // Clicked the track: center the thumb on the cursor, then drag from there.
                scrollGrabOffset = thumbH / 2;
                updateScrollFromMouse(mouseY);
            }
            return true;
        }
        if (button == 0 && !collapsed) {
            if (ticksBoxVisible && clickEditor(ticksBox, ticksBoxX, ticksBoxY, mouseX, mouseY)) {
                return true;
            }
            if (feBoxVisible && clickEditor(feBox, feBoxX, feBoxY, mouseX, mouseY)) {
                return true;
            }
        }
        for (Hotspot hotspot : hotspots) {
            if (inside(mouseX, mouseY, hotspot.x, hotspot.y, hotspot.width, hotspot.height)) {
                Runnable target = button == 1 ? hotspot.rightAction : hotspot.action;
                if (target != null) {
                    clearEditorFocus();
                    playClick();
                    target.run();
                }
                return true;
            }
        }
        clearEditorFocus();
        return true;
    }

    public boolean mouseDragged(double mouseX, double mouseY, int button) {
        if (draggingScrollbar && button == 0) {
            updateScrollFromMouse(mouseY);
            return true;
        }
        return false;
    }

    public boolean mouseReleased() {
        if (draggingScrollbar) {
            draggingScrollbar = false;
            return true;
        }
        return false;
    }

    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (inside(mouseX, mouseY, tabX, tabY, TAB_WIDTH, TAB_HEIGHT)) {
            // The tab is part of the panel: the wheel must not zoom the canvas underneath it.
            return true;
        }
        if (collapsed || !inside(mouseX, mouseY, panelX, panelY, panelW, panelH)) {
            return false;
        }
        if (delta == 0.0d || maxScroll <= 0) {
            return true;
        }
        int step = (int) Math.signum(delta) * 16;
        scroll = Math.max(0, Math.min(maxScroll, scroll - step));
        return true;
    }

    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        EditBox focused = focusedEditor();
        if (focused == null) {
            return false;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            focused.setFocused(false);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            FlowNode selected = session.selectedNode();
            if (selected != null && applyManual(selected)) {
                focused.setFocused(false);
            }
            return true;
        }
        focused.keyPressed(keyCode, scanCode, modifiers);
        return true;
    }

    public boolean charTyped(char codePoint, int modifiers) {
        EditBox focused = focusedEditor();
        return focused != null && focused.charTyped(codePoint, modifiers);
    }

    // --- Section renderers ------------------------------------------------------------------
    // All strings come from TextCache (§6.3): no translation lookups, number formatting, recipe
    // index queries or width fitting happen per frame.

    private int drawHeaderAndActions(GuiGraphics graphics, FlowNode node, TextCache t, int x, int y, int width,
                                     int mouseX, int mouseY) {
        ResourceKey key = node.primaryResource();
        VanillaGuiStyle.drawInsetSlot(graphics, x, y);
        ResourceIconRenderer.render(graphics, key, x + 1, y + 1, 1.0f);

        // Name (up to 2 lines) + kind name in the node's accent colour (§5.1)
        int ny = y + 1;
        for (String line : t.nameLines) {
            graphics.drawString(font, line, x + 22, ny, VanillaGuiStyle.TEXT, false);
            ny += 9;
        }
        graphics.drawString(font, t.kindLine, x + 22, ny + 1, t.kindColor, false);
        y += t.nameLines.size() > 1 ? 30 : 22;

        graphics.drawString(font, t.needLine, x, y, t.needColor, false);
        y += LINE_HEIGHT;
        graphics.drawString(font, t.grossLine, x, y, VanillaGuiStyle.TEXT_SUB, false);
        y += LINE_HEIGHT + 2;

        int halfW = (width - 2) / 2;
        bevelButton(graphics, t.itemRecipeLabel, x, y, halfW, BTN_H, mouseX, mouseY,
                () -> ViewerNavigationBridge.showRecipes(key), null);
        bevelButton(graphics, t.itemUsesLabel, x + halfW + 2, y, width - halfW - 2, BTN_H, mouseX, mouseY,
                () -> ViewerNavigationBridge.showUses(key), null);
        y += BTN_H + 4;

        if (node.truncatedByDepth()) {
            graphics.drawString(font, t.depthHint, x, y, VanillaGuiStyle.TEXT_BAD, false);
            y += LINE_HEIGHT + 2;
        }
        return y;
    }

    private int drawMachineSection(GuiGraphics graphics, FlowNode node, TextCache t, int x, int y, int width,
                                   int mouseX, int mouseY) {
        y = sectionHeader(graphics, t.tierSection, x, y, width);
        ResourceKey machineKey = t.machineKey;
        if (machineKey != null) {
            VanillaGuiStyle.drawInsetSlot(graphics, x, y);
            ResourceIconRenderer.render(graphics, machineKey, x + 1, y + 1, 1.0f);
            graphics.drawString(font, t.machineName, x + 22, y + 1, VanillaGuiStyle.TEXT, false);
            graphics.drawString(font, t.machineCost, x + 22, y + 11, VanillaGuiStyle.TEXT_SUB, false);
            y += 21;
        } else {
            graphics.drawString(font, t.machineName, x, y, VanillaGuiStyle.TEXT, false);
            y += LINE_HEIGHT;
        }

        // Accuracy badge
        AccuracyLevel acc = node.recipe().processSpec().accuracy();
        VanillaGuiStyle.drawBadge(graphics, font, x, y, t.accuracyName,
                VanillaGuiStyle.accuracyBadgeBg(acc), VanillaGuiStyle.accuracyBadgeFg(acc));
        y += 13;

        // Machine recipe / chart buttons
        if (machineKey != null) {
            int halfW = (width - 2) / 2;
            bevelButton(graphics, t.machineRecipeLabel, x, y, halfW, BTN_H, mouseX, mouseY,
                    () -> openMachineRecipe(machineKey), null);
            bevelButton(graphics, t.machineChartLabel, x + halfW + 2, y, width - halfW - 2, BTN_H,
                    mouseX, mouseY, () -> openMachineChart(machineKey), null);
            y += BTN_H + 3;
        }

        // Tier switcher: [◀] [  Elite  ] [▶]
        int arrowW = 16;
        int centerW = tierCenterWidth(width);
        bevelButton(graphics, "◀", x, y, arrowW, SMALL_BTN_H, mouseX, mouseY,
                () -> cycleTier(node, -1), null);
        VanillaGuiStyle.drawInsetArea(graphics, x + arrowW + 2, y, centerW, SMALL_BTN_H);
        graphics.drawString(font, t.tierLabel,
                x + arrowW + 2 + (centerW - t.tierLabelW) / 2, y + 3, VanillaGuiStyle.TEXT_ON_DARK, true);
        addHotspot(x + arrowW + 2, y, centerW, SMALL_BTN_H,
                () -> cycleTier(node, 1), () -> cycleTier(node, -1), true);
        bevelButton(graphics, "▶", x + width - arrowW, y, arrowW, SMALL_BTN_H, mouseX, mouseY,
                () -> cycleTier(node, 1), null);
        return y + SMALL_BTN_H + 6;
    }

    private int drawUpgrades(GuiGraphics graphics, FlowNode node, TextCache t, int x, int y, int width,
                             int mouseX, int mouseY) {
        List<UpgradeType> upgrades = node.recipe().processSpec().supportedUpgrades();
        if (upgrades.isEmpty()) {
            return y;
        }
        y = sectionHeader(graphics, t.upgradeSection, x, y, width);
        int btnW = 14;
        int countBoxW = 24;
        int maxW = 24;
        for (int i = 0; i < upgrades.size(); i++) {
            UpgradeType upgrade = upgrades.get(i);
            int count = appliedUpgradeCount(node, upgrade);
            graphics.drawString(font, t.upgradeNames.get(i), x, y + 3, VanillaGuiStyle.TEXT, false);

            int cx = x + width - UPGRADE_CONTROLS_W;
            bevelButton(graphics, "-", cx, y, btnW, SMALL_BTN_H, mouseX, mouseY,
                    () -> session.setUpgradeCount(node.nodeId(), upgrade.id(), Math.max(0, count - 1)), null);
            cx += btnW + 2;
            VanillaGuiStyle.drawInsetArea(graphics, cx, y, countBoxW, SMALL_BTN_H);
            String val = t.upgradeValues.get(i);
            graphics.drawString(font, val, cx + (countBoxW - font.width(val)) / 2, y + 3,
                    count > 0 ? 0xFF80EE80 : VanillaGuiStyle.TEXT_ON_DARK, true);
            cx += countBoxW + 2;
            bevelButton(graphics, "+", cx, y, btnW, SMALL_BTN_H, mouseX, mouseY,
                    () -> session.setUpgradeCount(node.nodeId(), upgrade.id(),
                            Math.min(upgrade.maxCount(), count + 1)), null);
            cx += btnW + 2;
            bevelButton(graphics, t.maxLabel, cx, y, maxW, SMALL_BTN_H, mouseX, mouseY,
                    () -> session.setUpgradeCount(node.nodeId(), upgrade.id(), upgrade.maxCount()), null);
            y += SMALL_BTN_H + 2;
        }
        return y + 4;
    }

    private int drawManual(GuiGraphics graphics, FlowNode node, TextCache t, int x, int y, int width,
                           int mouseX, int mouseY) {
        y = sectionHeader(graphics, t.manualSection, x, y, width);
        int inputWidth = Math.max(36, width - MANUAL_LABEL_W - 2);
        ticksBoxX = x + MANUAL_LABEL_W;
        ticksBoxY = y;
        feBoxX = x + MANUAL_LABEL_W;
        feBoxY = y + ROW_HEIGHT + 2;
        ticksBoxVisible = ticksBoxY + ROW_HEIGHT > clipTop && ticksBoxY < clipBottom;
        feBoxVisible = feBoxY + ROW_HEIGHT > clipTop && feBoxY < clipBottom;
        if (ticksBoxVisible) {
            ticksBox.setX(ticksBoxX);
            ticksBox.setY(ticksBoxY);
            ticksBox.setWidth(inputWidth);
            ticksBox.render(graphics, mouseX, mouseY, 0.0f);
        }
        if (feBoxVisible) {
            feBox.setX(feBoxX);
            feBox.setY(feBoxY);
            feBox.setWidth(inputWidth);
            feBox.render(graphics, mouseX, mouseY, 0.0f);
        }
        graphics.drawString(font, t.ticksLabel, x, y + 4, VanillaGuiStyle.TEXT, false);
        graphics.drawString(font, t.feLabel, x, y + ROW_HEIGHT + 6, VanillaGuiStyle.TEXT, false);

        int btnY = y + (ROW_HEIGHT + 2) * 2 + 1;
        int halfW = (width - 2) / 2;
        bevelButton(graphics, t.applyLabel, x, btnY, halfW, SMALL_BTN_H, mouseX, mouseY,
                () -> applyManual(node), null);
        bevelButton(graphics, t.saveJsonLabel, x + halfW + 2, btnY, width - halfW - 2, SMALL_BTN_H,
                mouseX, mouseY, this::saveManualOverride, null);
        return btnY + SMALL_BTN_H + 6;
    }

    private int drawToggles(GuiGraphics graphics, FlowNode node, TextCache t, int x, int y, int width,
                            int mouseX, int mouseY) {
        boolean canStop = ChartSessionState.canToggleStop(node);
        boolean canCollapse = node.kind() != NodeKind.DERIVATIVE && node.kind() != NodeKind.CATALYST;
        if (!canStop && !canCollapse) {
            return y;
        }
        y = sectionHeader(graphics, t.toggleSection, x, y, width);
        if (canStop) {
            y = checkboxRow(graphics, t.pinLabel, t.pinned, x, y, width, mouseX, mouseY,
                    () -> session.toggleStopNode(node));
        }
        if (canCollapse) {
            y = checkboxRow(graphics, t.collapseLabel, t.collapsedNode, x, y, width, mouseX, mouseY,
                    () -> session.toggleCollapsed(node.nodeId()));
        }
        return y + 4;
    }

    private int checkboxRow(GuiGraphics graphics, String fittedLabel, boolean checked,
                            int x, int y, int width, int mouseX, int mouseY, Runnable action) {
        boolean hovered = mouseY >= clipTop && mouseY < clipBottom && inside(mouseX, mouseY, x, y, width, 14);
        if (hovered) {
            graphics.fill(x, y, x + width, y + 14, 0x30FFFFFF);
        }
        VanillaGuiStyle.drawCheckbox(graphics, font, x + 1, y + 2, checked, hovered);
        graphics.drawString(font, fittedLabel, x + 15, y + 3, VanillaGuiStyle.TEXT, false);
        addHotspot(x, y, width, 14, action, null, true);
        return y + 15;
    }

    private int drawRecipes(GuiGraphics graphics, FlowNode node, TextCache t, int x, int y, int width,
                            int mouseX, int mouseY) {
        y = sectionHeader(graphics, t.recipeSection, x, y, width);
        ResourceKey resource = node.primaryResource();
        for (RecipeRowText row : t.recipeRows) {
            String recipeId = row.recipeId();
            y = recipeRow(graphics, row, x, y, width, mouseX, mouseY,
                    () -> session.setRecipeOverride(resource, recipeId));
        }
        if (t.noProducers) {
            graphics.drawString(font, t.noRecipeLabel, x, y + 2, VanillaGuiStyle.TEXT_SUB, false);
            y += LINE_HEIGHT + 2;
        }
        return y + 4;
    }

    private int recipeRow(GuiGraphics graphics, RecipeRowText row, int x, int y, int width,
                          int mouseX, int mouseY, Runnable action) {
        if (y + RECIPE_ROW_HEIGHT <= clipTop || y >= clipBottom) {
            // Off screen: a resource can have hundreds of producers
            return y + RECIPE_ROW_HEIGHT + 1;
        }
        boolean selected = row.selected();
        boolean hovered = mouseY >= clipTop && mouseY < clipBottom
                && inside(mouseX, mouseY, x, y, width, RECIPE_ROW_HEIGHT);
        if (selected) {
            VanillaGuiStyle.drawBevelButtonBg(graphics, x, y, width, RECIPE_ROW_HEIGHT,
                    VanillaGuiStyle.ButtonState.ACTIVE);
        } else if (hovered) {
            graphics.fill(x, y, x + width, y + RECIPE_ROW_HEIGHT, VanillaGuiStyle.DROPDOWN_HOVER);
        } else {
            graphics.fill(x, y, x + width, y + RECIPE_ROW_HEIGHT, VanillaGuiStyle.ROW_STRIPE);
        }
        int titleColor = selected ? VanillaGuiStyle.TEXT_BTN_HOVER : VanillaGuiStyle.TEXT;
        graphics.drawString(font, row.label(), x + 3, y + 2, titleColor, selected);
        if (row.tag() != null) {
            graphics.drawString(font, row.tag(), x + width - 3 - row.tagWidth(), y + 2,
                    selected ? row.tagColorSelected() : row.tagColor(), selected);
        }
        if (hovered && row.tooltip() != null && mouseY >= clipTop && mouseY < clipBottom) {
            hoveredRecipeTooltip = row.tooltip();
        }
        if (row.detail() != null) {
            graphics.drawString(font, row.detail(), x + 5, y + 11,
                    selected ? VanillaGuiStyle.TEXT_ON_DARK : VanillaGuiStyle.TEXT_SUB, selected);
        }
        addHotspot(x, y, width, RECIPE_ROW_HEIGHT, action, null, true);
        return y + RECIPE_ROW_HEIGHT + 1;
    }

    private int sectionHeader(GuiGraphics graphics, String fittedTitle, int x, int y, int width) {
        graphics.drawString(font, fittedTitle, x, y, VanillaGuiStyle.TEXT, false);
        VanillaGuiStyle.drawDivider(graphics, x, y + 10, width);
        return y + 14;
    }

    // --- Text cache (§6.3) -------------------------------------------------------------------

    private static int tierCenterWidth(int width) {
        return Math.max(30, width - 16 * 2 - 4);
    }

    /**
     * Returns the cached strings for {@code node} at {@code width}. Rebuilt only when the graph
     * (every recompute creates new node records), the config, the recipe index, the language or
     * the content width changes.
     */
    private TextCache textsFor(FlowNode node, int width) {
        Language language = Language.getInstance();
        Object config = session.config();
        Object index = MekaFlowNeoForge.liveIndex();
        TextCache cached = textCache;
        if (cached != null && cached.node == node && cached.width == width && cached.language == language
                && cached.config == config && cached.index == index) {
            return cached;
        }
        TextCache built = buildTexts(node, width, language, config, index);
        textCache = built;
        return built;
    }

    private TextCache buildTexts(FlowNode node, int width, Language language, Object config, Object index) {
        TextCache t = new TextCache(node, width, language, config, index);
        ResourceKey key = node.primaryResource();

        // Header: name wrapped to at most 2 lines
        int nameW = Math.max(16, width - 22);
        List<FormattedText> split = font.getSplitter().splitLines(key.displayName(), nameW, Style.EMPTY);
        if (split.size() <= 1) {
            t.nameLines = List.of(VanillaGuiStyle.fit(font, key.displayName(), nameW));
        } else {
            String first = split.get(0).getString();
            String rest = key.displayName().substring(Math.min(key.displayName().length(), first.length()))
                    .stripLeading();
            t.nameLines = List.of(first, VanillaGuiStyle.fit(font, rest, nameW));
        }
        FlowGraph graph = session.graph();
        boolean root = graph != null && node.isRoot(graph.rootNodeId());
        t.kindColor = VanillaGuiStyle.nodeAccent(node, root);
        t.kindLine = VanillaGuiStyle.fit(font, Component.translatable("screen.mekaflow.inspector.depth",
                MachineResourceResolver.kindName(node.kind()), node.depth()).getString(), nameW);
        t.needLine = VanillaGuiStyle.fit(font, Component.translatable("screen.mekaflow.inspector.need",
                formatAmount(key, node.netRequired())).getString(), width);
        t.needColor = node.kind() == NodeKind.STOCK_SATISFIED ? VanillaGuiStyle.TEXT_GOOD : VanillaGuiStyle.TEXT;
        t.grossLine = VanillaGuiStyle.fit(font, Component.translatable("screen.mekaflow.inspector.gross_me",
                formatAmount(key, node.grossRequired()),
                formatAmount(key, node.stockAllocated())).getString(), width);
        t.itemRecipeLabel = tr("screen.mekaflow.inspector.button.item_recipe");
        t.itemUsesLabel = tr("screen.mekaflow.inspector.button.item_uses");
        t.depthHint = VanillaGuiStyle.fit(font, tr("screen.mekaflow.inspector.depth_hint"), width);

        // Machine / tier / upgrades / manual (production nodes only)
        if (node.recipe() != null) {
            NormalizedRecipe recipe = node.recipe();
            ProcessSpec spec = recipe.processSpec();
            t.tierSection = VanillaGuiStyle.fit(font, tr("screen.mekaflow.inspector.section.tier"), width);
            t.machineKey = MachineResourceResolver.resolveForNode(node);
            if (t.machineKey != null) {
                t.machineName = VanillaGuiStyle.fit(font, recipe.machineDisplayName(), width - 22);
                t.machineCost = VanillaGuiStyle.fit(font, QuantityFormatter.formatEnergyPerTick(node.activeFePerTick())
                        + " · " + QuantityFormatter.formatDurationTicks(node.nodeDurationTicks()), width - 22);
            } else {
                t.machineName = VanillaGuiStyle.fit(font, recipe.machineDisplayName(), width);
            }
            t.accuracyName = MachineResourceResolver.accuracyName(spec.accuracy());
            t.machineRecipeLabel = tr("screen.mekaflow.inspector.button.machine_recipe");
            t.machineChartLabel = tr("screen.mekaflow.inspector.button.machine_chart");
            MachineTier currentTier = node.appliedTier() == null ? spec.defaultTier() : node.appliedTier();
            t.tierLabel = VanillaGuiStyle.fit(font, MachineResourceResolver.tierName(currentTier),
                    tierCenterWidth(width) - 4);
            t.tierLabelW = font.width(t.tierLabel);

            t.upgradeSection = VanillaGuiStyle.fit(font, tr("screen.mekaflow.inspector.section.upgrades"), width);
            List<String> names = new ArrayList<>();
            List<String> values = new ArrayList<>();
            for (UpgradeType upgrade : spec.supportedUpgrades()) {
                names.add(VanillaGuiStyle.fit(font, MachineResourceResolver.upgradeName(upgrade),
                        Math.max(18, width - UPGRADE_CONTROLS_W - 2)));
                values.add(appliedUpgradeCount(node, upgrade) + "/" + upgrade.maxCount());
            }
            t.upgradeNames = names;
            t.upgradeValues = values;
            t.maxLabel = tr("screen.mekaflow.inspector.button.max");

            t.manualSection = VanillaGuiStyle.fit(font, tr("screen.mekaflow.inspector.section.manual"), width);
            t.ticksLabel = VanillaGuiStyle.fit(font, tr("screen.mekaflow.inspector.label.ticks"), MANUAL_LABEL_W - 2);
            t.feLabel = VanillaGuiStyle.fit(font, tr("screen.mekaflow.inspector.label.fe"), MANUAL_LABEL_W - 2);
            t.applyLabel = tr("screen.mekaflow.inspector.button.apply");
            t.saveJsonLabel = tr("screen.mekaflow.inspector.button.save_json");
        }

        // Toggles
        t.toggleSection = VanillaGuiStyle.fit(font, tr("screen.mekaflow.inspector.section.toggles"), width);
        t.pinned = node.stoppedByUser()
                || (node.kind() == NodeKind.RAW_MATERIAL && isStopped(node.primaryResource()));
        t.pinLabel = VanillaGuiStyle.fit(font, Component.translatable("screen.mekaflow.inspector.button.pin_raw",
                t.pinned ? "ON" : "OFF").getString(), width - 16);
        t.collapsedNode = session.settings().nodeOverride(node.nodeId()).collapsed();
        t.collapseLabel = VanillaGuiStyle.fit(font, Component.translatable("screen.mekaflow.inspector.button.collapse",
                t.collapsedNode ? "ON" : "OFF").getString(), width - 16);

        // Alternative recipes
        t.recipeSection = VanillaGuiStyle.fit(font, tr("screen.mekaflow.inspector.section.recipes"), width);
        String pinnedId = session.config() == null ? null : session.config().recipeOverrides().get(key);
        String activeId = node.recipe() == null ? null : node.recipe().recipeId();
        List<RecipeRowText> rows = new ArrayList<>();
        boolean autoSelected = pinnedId == null;
        String autoDetail = autoSelected && node.recipe() != null
                ? MachineResourceResolver.recipeIoSummary(node.recipe(), key) : null;
        String autoLabel = Component.translatable("screen.mekaflow.inspector.recipe.auto_pattern",
                tr("screen.mekaflow.pattern." + session.recipeTierPolicy().name().toLowerCase(Locale.ROOT)))
                .getString();
        rows.add(recipeRowText(autoLabel, autoDetail, null, autoSelected, null, width));
        RecipeGraphIndex liveIndex = MekaFlowNeoForge.liveIndex();
        List<NormalizedRecipe> producers = liveIndex.producersOf(key);
        // Every producer, in auto-selection order, assessed with exact path demand as the solver does.
        List<RecipeCandidate> candidates = producers.isEmpty() || graph == null
                ? List.of()
                : new ArrayList<>(liveIndex.rankCandidates(key, graph.consumerChainDemand(node.nodeId()),
                        session.recipeTierPolicy()));
        // For a conversion-loop root expanded one step via C1'/C1'', surface the chosen entry first.
        if (node.depth() == 0 && pinnedId == null && activeId != null && !candidates.isEmpty()
                && !candidates.get(0).recipe().recipeId().equals(activeId)) {
            for (int i = 1; i < candidates.size(); i++) {
                if (candidates.get(i).recipe().recipeId().equals(activeId)) {
                    RecipeCandidate chosen = candidates.remove(i);
                    candidates.add(0, chosen);
                    break;
                }
            }
        }
        for (int i = 0; i < producers.size(); i++) {
            RecipeCandidate candidate = i < candidates.size() ? candidates.get(i) : null;
            NormalizedRecipe recipe = candidate != null ? candidate.recipe() : producers.get(i);
            boolean selected = pinnedId != null
                    ? pinnedId.equals(recipe.recipeId())
                    : activeId != null && activeId.equals(recipe.recipeId());
            rows.add(recipeRowText(recipe.machineDisplayName(),
                    MachineResourceResolver.recipeIoSummary(recipe, key), recipe.recipeId(), selected,
                    candidate, width));
        }
        t.recipeRows = rows;
        t.noProducers = producers.isEmpty();
        t.noRecipeLabel = VanillaGuiStyle.fit(font, tr("screen.mekaflow.inspector.recipe.none"), width);
        return t;
    }

    private RecipeRowText recipeRowText(String label, @Nullable String detail, @Nullable String recipeId,
                                        boolean selected, @Nullable RecipeCandidate candidate, int width) {
        String prefix = selected ? "▸ " : "  ";
        String fittedDetail = detail == null || detail.isBlank() ? null : VanillaGuiStyle.fit(font, detail, width - 8);
        if (candidate == null) {
            return new RecipeRowText(VanillaGuiStyle.fit(font, prefix + label, width - 6), fittedDetail, recipeId,
                    selected, null, 0, 0, 0, null);
        }
        // A loop outranks the machine class: it decides whether auto-selection can use the recipe at all.
        String tagKey;
        int tagColor;
        int tagColorSelected;
        switch (candidate.loop()) {
            case CONVERSION -> {
                tagKey = "conversion";
                tagColor = TAG_CONVERSION;
                tagColorSelected = TAG_CONVERSION_SEL;
            }
            case FEEDBACK -> {
                tagKey = "feedback";
                tagColor = TAG_FEEDBACK;
                tagColorSelected = TAG_FEEDBACK_SEL;
            }
            default -> {
                switch (candidate.tier()) {
                    case SHORTCUT -> {
                        tagKey = "shortcut";
                        tagColor = TAG_SHORTCUT;
                        tagColorSelected = TAG_SHORTCUT_SEL;
                    }
                    case ADVANCED -> {
                        tagKey = "advanced";
                        tagColor = TAG_ADVANCED;
                        tagColorSelected = TAG_ADVANCED_SEL;
                    }
                    default -> {
                        tagKey = "standard";
                        tagColor = TAG_STANDARD;
                        tagColorSelected = TAG_STANDARD_SEL;
                    }
                }
            }
        }
        String tag = tr("screen.mekaflow.inspector.recipe.tag." + tagKey);
        int tagW = font.width(tag);
        String fittedLabel = VanillaGuiStyle.fit(font, prefix + label, Math.max(12, width - 6 - tagW - 4));
        return new RecipeRowText(fittedLabel, fittedDetail, recipeId, selected, tag, tagW, tagColor,
                tagColorSelected, recipeTooltip(candidate));
    }

    /** Explains the row's tags: machine class, loop status, and the step counts behind them. */
    private List<Component> recipeTooltip(RecipeCandidate candidate) {
        List<Component> lines = new ArrayList<>();
        int threshold = MekaFlowNeoForge.liveIndex().advancedMachineThreshold();
        String tierKey = candidate.tier().name().toLowerCase(Locale.ROOT);
        VanillaGuiStyle.addWrapped(font, lines, Component.translatable(
                "screen.mekaflow.inspector.recipe.tip." + tierKey, threshold).getString(),
                RECIPE_TIP_W, ChatFormatting.WHITE);
        if (candidate.loop() != RecipeCandidate.LoopStatus.NONE) {
            String loopKey = candidate.loop().name().toLowerCase(Locale.ROOT);
            VanillaGuiStyle.addWrapped(font, lines, tr("screen.mekaflow.inspector.recipe.tip." + loopKey),
                    RECIPE_TIP_W, candidate.loop() == RecipeCandidate.LoopStatus.CONVERSION
                            ? ChatFormatting.RED : ChatFormatting.LIGHT_PURPLE);
        }
        lines.add(Component.translatable("screen.mekaflow.inspector.recipe.tip.steps",
                stepText(candidate.recipeSteps()), stepText(candidate.machineLevel()))
                .withStyle(ChatFormatting.GRAY));
        return List.copyOf(lines);
    }

    private static String stepText(OptionalInt steps) {
        return steps.isPresent() ? Integer.toString(steps.getAsInt()) : "?";
    }

    private record RecipeRowText(String label, @Nullable String detail, @Nullable String recipeId, boolean selected,
                                 @Nullable String tag, int tagWidth, int tagColor, int tagColorSelected,
                                 @Nullable List<Component> tooltip) {
    }

    private static final class TextCache {
        final FlowNode node;
        final int width;
        final Language language;
        final Object config;
        final Object index;

        List<String> nameLines = List.of();
        String kindLine = "";
        int kindColor;
        String needLine = "";
        int needColor;
        String grossLine = "";
        String itemRecipeLabel = "";
        String itemUsesLabel = "";
        String depthHint = "";

        String tierSection = "";
        @Nullable
        ResourceKey machineKey;
        String machineName = "";
        String machineCost = "";
        String accuracyName = "";
        String machineRecipeLabel = "";
        String machineChartLabel = "";
        String tierLabel = "";
        int tierLabelW;

        String upgradeSection = "";
        List<String> upgradeNames = List.of();
        List<String> upgradeValues = List.of();
        String maxLabel = "";

        String manualSection = "";
        String ticksLabel = "";
        String feLabel = "";
        String applyLabel = "";
        String saveJsonLabel = "";

        String toggleSection = "";
        boolean pinned;
        String pinLabel = "";
        boolean collapsedNode;
        String collapseLabel = "";

        String recipeSection = "";
        List<RecipeRowText> recipeRows = List.of();
        boolean noProducers;
        String noRecipeLabel = "";

        TextCache(FlowNode node, int width, Language language, @Nullable Object config, Object index) {
            this.node = node;
            this.width = width;
            this.language = language;
            this.config = config;
            this.index = index;
        }
    }

    private void bevelButton(GuiGraphics graphics, String label, int x, int y, int width, int height,
                             int mouseX, int mouseY, Runnable action, @Nullable Runnable rightAction) {
        boolean hovered = mouseY >= clipTop && mouseY < clipBottom && inside(mouseX, mouseY, x, y, width, height);
        VanillaGuiStyle.drawBevelButton(graphics, font, x, y, width, height,
                hovered ? VanillaGuiStyle.ButtonState.HOVER : VanillaGuiStyle.ButtonState.NORMAL,
                label);
        addHotspot(x, y, width, height, action, rightAction, true);
    }

    private void addHotspot(int x, int y, int width, int height, Runnable action,
                            @Nullable Runnable rightAction, boolean clipped) {
        int top = clipped ? Math.max(y, clipTop) : y;
        int bottom = clipped ? Math.min(y + height, clipBottom) : y + height;
        if (bottom <= top) {
            return;
        }
        hotspots.add(new Hotspot(x, top, width, bottom - top, action, rightAction));
    }

    // --- Actions & state helpers ------------------------------------------------------------

    private void updateScrollFromMouse(double mouseY) {
        int range = Math.max(1, clipBottom - clipTop - 2 - thumbH);
        double thumbTop = mouseY - scrollGrabOffset - (clipTop + 1);
        double ratio = Math.max(0.0d, Math.min(1.0d, thumbTop / range));
        scroll = Math.max(0, Math.min(maxScroll, (int) Math.round(ratio * maxScroll)));
    }

    private void openMachineRecipe(ResourceKey machineKey) {
        if (!ViewerNavigationBridge.showRecipes(machineKey)) {
            statusSink.accept(tr("screen.mekaflow.status.no_machine_recipe"));
        }
    }

    private void openMachineChart(ResourceKey machineKey) {
        session.navigateTo(machineKey, ChartDirection.UPSTREAM);
        onChartNavigated.run();
    }

    private void cycleTier(FlowNode node, int step) {
        ProcessSpec spec = node.recipe().processSpec();
        List<MachineTier> tiers = spec.availableTiers();
        if (tiers.isEmpty()) {
            return;
        }
        String currentId = node.appliedTier() == null ? spec.defaultTier().id() : node.appliedTier().id();
        int current = 0;
        for (int i = 0; i < tiers.size(); i++) {
            if (tiers.get(i).id().equals(currentId)) {
                current = i;
                break;
            }
        }
        MachineTier next = tiers.get(Math.floorMod(current + step, tiers.size()));
        session.setNodeTier(node.nodeId(), next.id());
        statusSink.accept(Component.translatable("screen.mekaflow.status.tier",
                MachineResourceResolver.tierName(next)).getString());
    }

    private boolean applyManual(FlowNode node) {
        try {
            BigRational ticks = parseNonNegative(ticksBox.getValue(), "Ticks");
            BigRational fe = parseNonNegative(feBox.getValue(), "FE/t");
            session.setManualProcess(node.nodeId(), ticks, fe);
            statusSink.accept(tr("screen.mekaflow.status.manual_applied"));
            return true;
        } catch (RuntimeException exception) {
            statusSink.accept(exception.getMessage());
            return false;
        }
    }

    private void saveManualOverride() {
        FlowNode node = session.selectedNode();
        if (node == null || node.recipe() == null) {
            return;
        }
        String categoryId = node.recipe().categoryId();
        if (categoryId == null || categoryId.isBlank()) {
            return;
        }
        try {
            BigRational ticks = parseNonNegative(ticksBox.getValue(), "Ticks");
            BigRational fe = parseNonNegative(feBox.getValue(), "FE/t");
            JsonProfileProvider.saveUserOverride(categoryId, ticks, fe);
            session.setManualProcess(node.nodeId(), ticks, fe);
            statusSink.accept(Component.translatable("screen.mekaflow.status.manual_saved",
                    categoryId).getString());
        } catch (RuntimeException exception) {
            statusSink.accept(exception.getMessage());
        }
    }

    private void syncEditors(FlowNode node) {
        String recipeId = node.recipe() == null ? "" : node.recipe().recipeId();
        String key = node.nodeId() + "|" + recipeId;
        if (key.equals(syncedNodeKey)) {
            return;
        }
        String prevNodeId = syncedNodeKey.isEmpty() ? "" : syncedNodeKey.substring(0, syncedNodeKey.indexOf('|'));
        if (!node.nodeId().equals(prevNodeId)) {
            scroll = 0;
            maxScroll = 0;
        }
        syncedNodeKey = key;
        NodeOverride override = session.settings().nodeOverride(node.nodeId());
        BigRational ticks = override.manualBaseTicks();
        BigRational fe = override.manualBaseFePerTick();
        if (node.recipe() != null) {
            ProcessSpec spec = node.recipe().processSpec();
            if (ticks == null) {
                ticks = spec.baseTicks();
            }
            if (fe == null) {
                fe = spec.baseFePerTick();
            }
        }
        ticksBox.setValue(ticks == null ? "0" : ticks.toExactString());
        feBox.setValue(fe == null ? "0" : fe.toExactString());
        clearEditorFocus();
    }

    private boolean clickEditor(EditBox box, int x, int y, double mouseX, double mouseY) {
        int top = Math.max(y, clipTop);
        int bottom = Math.min(y + box.getHeight(), clipBottom);
        if (bottom <= top || !inside(mouseX, mouseY, x, top, box.getWidth(), bottom - top)) {
            return false;
        }
        ticksBox.setFocused(box == ticksBox);
        feBox.setFocused(box == feBox);
        box.mouseClicked(mouseX, mouseY, 0);
        return true;
    }

    @Nullable
    private EditBox focusedEditor() {
        if (ticksBoxVisible && ticksBox.isFocused()) {
            return ticksBox;
        }
        if (feBoxVisible && feBox.isFocused()) {
            return feBox;
        }
        return null;
    }

    private void clearEditorFocus() {
        ticksBox.setFocused(false);
        feBox.setFocused(false);
    }

    private boolean isStopped(ResourceKey resource) {
        return session.config() != null && session.config().stopResources().contains(resource);
    }

    private static int appliedUpgradeCount(FlowNode node, UpgradeType upgrade) {
        Integer count = node.appliedUpgrades().get(upgrade.id());
        return count == null ? 0 : Math.max(0, Math.min(upgrade.maxCount(), count));
    }

    private static BigRational parseNonNegative(String raw, String label) {
        if (raw == null || raw.isBlank()) {
            return BigRational.ZERO;
        }
        BigRational value = BigRational.parse(raw.trim());
        if (value.isNegative()) {
            throw new IllegalArgumentException(label + " must be >= 0");
        }
        return value;
    }

    private static String formatAmount(ResourceKey key, BigRational amount) {
        return MachineResourceResolver.formatAmount(key, amount);
    }

    private static String tr(String key) {
        return Component.translatable(key).getString();
    }

    private static void playClick() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null) {
            minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
        }
    }

    private static boolean inside(double mouseX, double mouseY, int x, int y, int width, int height) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    private record Hotspot(int x, int y, int width, int height,
                           Runnable action, @Nullable Runnable rightAction) {
    }
}
