package com.mekaflow.neoforge.client.ui;

import com.mekaflow.core.graph.ChartDirection;
import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.graph.FlowNode;
import com.mekaflow.core.graph.GraphSummary;
import com.mekaflow.core.graph.MachineRequirement;
import com.mekaflow.core.graph.NodeKind;
import com.mekaflow.core.layout.ChartLayout;
import com.mekaflow.core.layout.NodeLayout;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.math.QuantityFormatter;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.neoforge.ModIntegrations;
import com.mekaflow.neoforge.client.ClientStockCache;
import com.mekaflow.neoforge.extract.ViewerNavigationBridge;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Centered Minecraft-styled summary modal opened from the toolbar "Materials" button or {@code B}.
 *
 * <p>Has four creative-inventory-style top tabs (Raw Materials, ME Stock, Machines, Power / Time).
 * When closed, it consumes zero render cost and frees the full screen for the chart canvas.</p>
 *
 * <p>Every string, colour, icon key and sort order shown in the list is built once per
 * {@link FlowGraph} (plus language / width / stock-refresh changes) in {@link ModalCache};
 * the per-frame work is reading the cached rows (§6.3).</p>
 */
public final class SummaryModal {

    private static final int TAB_HEIGHT = 22;
    private static final int ROW_HEIGHT = 20;
    private static final int HEADER_HEIGHT = 18;
    private static final int FOOTER_HEIGHT = 16;
    private static final int STOCK_HEADER_PX = 16;
    private static final int TAB_STOCK = 1;

    private static final String[] TAB_KEYS = {
            "screen.mekaflow.summary.tab.raw",
            "screen.mekaflow.summary.tab.stock",
            "screen.mekaflow.summary.tab.machines",
            "screen.mekaflow.summary.tab.totals"
    };

    private static final Item[] TAB_ICONS = {
            Items.CHEST,
            Items.ENDER_CHEST,
            Items.FURNACE,
            Items.REDSTONE
    };

    private static final DateTimeFormatter CLOCK =
            DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).withZone(ZoneId.systemDefault());

    private final ChartSessionState session;
    private final Font font;
    private final List<Hotspot> hotspots = new ArrayList<>();
    /** AE2 / AppMek present: without them the ME stock tab is shown disabled (§3.2). */
    private final boolean meAvailable;

    private Consumer<String> statusSink = message -> {
    };
    private Runnable onChartNavigated = () -> {
    };
    private Consumer<NodeLayout> onFocusNode = layout -> {
    };

    private int scroll;
    private int maxScroll;
    private boolean draggingScrollbar;
    private int scrollGrabOffset;
    private int thumbH = 15;
    private int thumbOffset;

    private int modalX;
    private int modalY;
    private int modalW;
    private int modalH;
    private int listX;
    private int listY;
    private int listW;
    private int listH;
    private int scrollBarX;

    @Nullable
    private ResourceKey hoveredResource;
    @Nullable
    private Component hoveredTabTooltip;

    @Nullable
    private ModalCache cache;

    public SummaryModal(ChartSessionState session) {
        this.session = session;
        this.font = Minecraft.getInstance().font;
        this.meAvailable = isMeAvailable();
    }

    /**
     * Whether an ME integration mod is loaded (AE2, or AppMek which builds on it).
     */
    public static boolean isMeAvailable() {
        return ModIntegrations.isLoaded(ModIntegrations.AE2) || ModIntegrations.isLoaded(ModIntegrations.APPMEK);
    }

    public void setStatusSink(Consumer<String> statusSink) {
        this.statusSink = statusSink == null ? message -> {
        } : statusSink;
    }

    public void setOnChartNavigated(Runnable onChartNavigated) {
        this.onChartNavigated = onChartNavigated == null ? () -> {
        } : onChartNavigated;
    }

    public void setOnFocusNode(Consumer<NodeLayout> onFocusNode) {
        this.onFocusNode = onFocusNode == null ? layout -> {
        } : onFocusNode;
    }

    public boolean isOpen() {
        return session.isSummaryOpen();
    }

    public void open() {
        session.setSummaryOpen(true);
        cache = null;
        scroll = 0;
        draggingScrollbar = false;
    }

    public void close() {
        session.setSummaryOpen(false);
        draggingScrollbar = false;
        hoveredResource = null;
        hoveredTabTooltip = null;
    }

    public void toggle() {
        if (isOpen()) {
            close();
        } else {
            open();
        }
    }

    public void render(GuiGraphics graphics, int screenW, int screenH, int toolbarH,
                       int mouseX, int mouseY) {
        if (!isOpen()) {
            return;
        }
        hotspots.clear();
        hoveredResource = null;
        hoveredTabTooltip = null;

        modalW = clamp(screenW - 40, 260, 420);
        modalH = clamp(screenH - toolbarH - 20, 100, 300);
        modalX = (screenW - modalW) / 2;
        modalY = Math.max(toolbarH + TAB_HEIGHT + 2,
                toolbarH + (screenH - toolbarH - modalH) / 2 + 10);
        // Keep the list bottom and footer on screen on short windows.
        modalY = Math.max(0, Math.min(modalY, screenH - modalH - 2));

        listX = modalX + 7;
        listY = modalY + HEADER_HEIGHT;
        listW = modalW - 14 - 8;
        listH = Math.max(24, modalH - HEADER_HEIGHT - FOOTER_HEIGHT);
        scrollBarX = listX + listW + 2;

        if (!meAvailable && session.summaryTab() == TAB_STOCK) {
            session.setSummaryTab(0);
        }
        int activeTab = session.summaryTab();
        int tabCount = TAB_KEYS.length;
        int tabW = Math.min(92, (modalW - 8) / tabCount);
        int tabStartX = modalX + 4;
        int tabY = modalY - TAB_HEIGHT;

        FlowGraph graph = session.graph();
        ModalCache c = cacheFor(graph, tabW);

        // Full-screen dim scrim
        graphics.fill(0, 0, screenW, screenH, VanillaGuiStyle.SCRIM);

        // Draw inactive tabs behind the main panel first
        for (int i = 0; i < tabCount; i++) {
            if (i == activeTab) {
                continue;
            }
            int tx = tabStartX + i * tabW;
            boolean disabled = !isTabEnabled(i);
            boolean hovered = inside(mouseX, mouseY, tx, tabY + 2, tabW, TAB_HEIGHT - 2);
            VanillaGuiStyle.drawTopTab(graphics, tx, tabY, tabW, TAB_HEIGHT, false, hovered && !disabled, disabled);
            drawTabContents(graphics, c, i, tx, tabY + 2, tabW, TAB_HEIGHT - 2, false, hovered, disabled);
            if (!disabled) {
                final int tabIdx = i;
                addHotspot(tx, tabY, tabW, TAB_HEIGHT, () -> selectTab(tabIdx), null);
            } else {
                // Swallow the click so it does not fall through to "click outside closes".
                addHotspot(tx, tabY, tabW, TAB_HEIGHT, null, null);
            }
        }

        // Main panel body
        VanillaGuiStyle.drawPanel(graphics, modalX, modalY, modalW, modalH);

        // Draw active tab on top so its bottom seamlessly merges into the panel face
        {
            int tx = tabStartX + activeTab * tabW;
            boolean hovered = inside(mouseX, mouseY, tx, tabY, tabW, TAB_HEIGHT);
            VanillaGuiStyle.drawTopTab(graphics, tx, tabY, tabW, TAB_HEIGHT, true, hovered, false);
            drawTabContents(graphics, c, activeTab, tx, tabY, tabW, TAB_HEIGHT, true, hovered, false);
            final int tabIdx = activeTab;
            addHotspot(tx, tabY, tabW, TAB_HEIGHT, () -> selectTab(tabIdx), null);
        }

        // Title & close button
        graphics.drawString(font, c.titles[activeTab], modalX + 8, modalY + 6, VanillaGuiStyle.TEXT_TITLE, false);

        int closeX = modalX + modalW - 16;
        int closeY = modalY + 4;
        boolean closeHovered = inside(mouseX, mouseY, closeX, closeY, 12, 12);
        VanillaGuiStyle.drawBevelButton(graphics, font, closeX, closeY, 12, 12,
                closeHovered ? VanillaGuiStyle.ButtonState.HOVER : VanillaGuiStyle.ButtonState.NORMAL,
                "×");
        addHotspot(closeX, closeY, 12, 12, this::close, null);

        // Recessed content area
        VanillaGuiStyle.drawInsetArea(graphics, listX, listY, listW, listH);

        int headerPx = graph != null && activeTab == 1 ? STOCK_HEADER_PX : 0;
        int totalRows = graph == null ? 0 : switch (activeTab) {
            case 0 -> c.rawRows.size();
            case 1 -> c.stockRows.size();
            case 2 -> c.machineRows.size();
            default -> c.totalRows.size();
        };
        int visibleRows = Math.max(1, (listH - 4 - headerPx) / ROW_HEIGHT);
        maxScroll = Math.max(0, totalRows - visibleRows);
        scroll = clamp(scroll, 0, maxScroll);

        if (graph == null) {
            graphics.drawString(font, c.noChart, listX + 6, listY + 6, VanillaGuiStyle.TEXT_SUB, false);
        } else {
            int x = listX + 2;
            int y = listY + 2;
            int w = listW - 4;
            int h = listH - 4;
            graphics.enableScissor(listX + 1, listY + 1, listX + listW - 1, listY + listH - 1);
            try {
                switch (activeTab) {
                    case 0 -> drawResourceRows(graphics, graph, c.rawRows, c.rawEmpty,
                            x, y, w, h, mouseX, mouseY);
                    case 1 -> {
                        drawStockHeader(graphics, c, x, y, w);
                        drawResourceRows(graphics, graph, c.stockRows, c.stockEmpty,
                                x, y + headerPx, w, h - headerPx, mouseX, mouseY);
                    }
                    case 2 -> drawMachineRows(graphics, graph, c, x, y, w, h, mouseX, mouseY);
                    default -> drawTotalsRows(graphics, c, x, y, w, h);
                }
            } finally {
                graphics.disableScissor();
            }
        }

        // Scrollbar. Tabs with a header line (ME stock) have fewer rows available for the list.
        thumbH = totalRows <= visibleRows
                ? listH - 2
                : Math.max(15, (int) Math.round((double) visibleRows / Math.max(1, totalRows) * (listH - 2)));
        thumbOffset = maxScroll == 0
                ? 0
                : (int) Math.round((double) scroll / maxScroll * Math.max(0, (listH - 2) - thumbH));
        boolean sbHover = draggingScrollbar || inside(mouseX, mouseY, scrollBarX, listY, 6, listH);
        VanillaGuiStyle.drawScrollbar(graphics, scrollBarX, listY, listH, thumbOffset, thumbH, sbHover);

        // Footer
        graphics.drawString(font, c.footers[activeTab],
                modalX + 8, modalY + modalH - FOOTER_HEIGHT + 4, VanillaGuiStyle.TEXT_SUB, false);

        if (hoveredTabTooltip != null) {
            graphics.renderComponentTooltip(font, List.of(hoveredTabTooltip), mouseX, mouseY);
        }
    }

    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!isOpen()) {
            return false;
        }
        if (button == 0 && inside(mouseX, mouseY, scrollBarX - 1, listY, 8, listH)) {
            if (maxScroll > 0) {
                draggingScrollbar = true;
                int thumbTop = listY + 1 + thumbOffset;
                if (mouseY >= thumbTop && mouseY < thumbTop + thumbH) {
                    // Grabbed the thumb: keep the grab point under the cursor while dragging.
                    scrollGrabOffset = (int) mouseY - thumbTop;
                } else {
                    // Clicked the track: center the thumb on the cursor, then drag from there.
                    scrollGrabOffset = thumbH / 2;
                    updateScrollFromMouse(mouseY);
                }
            }
            return true;
        }
        // Check hotspots (tabs, close button, rows, inline machine buttons)
        for (Hotspot hotspot : hotspots) {
            if (inside(mouseX, mouseY, hotspot.x, hotspot.y, hotspot.width, hotspot.height)) {
                if (button != 0 && button != 1) {
                    return true;
                }
                Runnable target = button == 1 ? hotspot.rightAction : hotspot.action;
                if (target != null) {
                    playClick();
                    target.run();
                }
                return true;
            }
        }
        // Click inside modal panel consumes event; click on outer scrim closes modal
        int tabTop = modalY - TAB_HEIGHT;
        if (!inside(mouseX, mouseY, modalX, tabTop, modalW, modalH + TAB_HEIGHT)) {
            playClick();
            close();
        }
        return true;
    }

    public boolean mouseDragged(double mouseX, double mouseY, int button) {
        if (!isOpen()) {
            return false;
        }
        if (draggingScrollbar && button == 0) {
            updateScrollFromMouse(mouseY);
        }
        return true;
    }

    public boolean mouseReleased(int button) {
        if (draggingScrollbar) {
            draggingScrollbar = false;
            return true;
        }
        return isOpen();
    }

    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (!isOpen()) {
            return false;
        }
        if (delta != 0.0d && maxScroll > 0) {
            scroll = clamp(scroll - (int) Math.signum(delta), 0, maxScroll);
        }
        return true;
    }

    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (!isOpen()) {
            return false;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE || keyCode == GLFW.GLFW_KEY_B) {
            playClick();
            close();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_TAB) {
            int step = Screen.hasShiftDown() ? -1 : 1;
            int next = session.summaryTab();
            do {
                next = Math.floorMod(next + step, TAB_KEYS.length);
            } while (!isTabEnabled(next));
            selectTab(next);
            playClick();
            return true;
        }
        if (keyCode >= GLFW.GLFW_KEY_1 && keyCode <= GLFW.GLFW_KEY_4) {
            int tab = keyCode - GLFW.GLFW_KEY_1;
            if (isTabEnabled(tab)) {
                selectTab(tab);
                playClick();
            }
            return true;
        }
        if (hoveredResource != null) {
            if (keyCode == GLFW.GLFW_KEY_R) {
                ViewerNavigationBridge.showRecipes(hoveredResource);
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_U) {
                ViewerNavigationBridge.showUses(hoveredResource);
                return true;
            }
        }
        return true;
    }

    // --- Tab rendering ----------------------------------------------------------------------

    private boolean isTabEnabled(int tab) {
        return tab != TAB_STOCK || meAvailable;
    }

    private void drawTabContents(GuiGraphics graphics, ModalCache c, int tabIndex, int x, int y, int w, int h,
                                 boolean selected, boolean hovered, boolean disabled) {
        if (w >= 64) {
            ResourceIconRenderer.renderVanillaItem(graphics, TAB_ICONS[tabIndex], x + 4, y + 3, 0.875f);
            int color = disabled ? VanillaGuiStyle.TEXT_DISABLED
                    : (selected ? VanillaGuiStyle.TEXT : VanillaGuiStyle.TEXT_SUB);
            graphics.drawString(font, c.tabLabels[tabIndex], x + 20, y + (h - font.lineHeight) / 2 + 1, color, false);
            if (hovered && disabled) {
                hoveredTabTooltip = c.meUnavailable;
            }
        } else {
            int iconX = x + (w - 14) / 2;
            ResourceIconRenderer.renderVanillaItem(graphics, TAB_ICONS[tabIndex], iconX, y + 3, 0.875f);
            if (hovered) {
                hoveredTabTooltip = disabled ? c.meUnavailable : Component.literal(c.tabNames[tabIndex]);
            }
        }
    }

    /**
     * Icon / name / right-aligned value columns (Raw Materials and ME Stock tabs).
     */
    private int drawResourceRows(GuiGraphics graphics, FlowGraph graph, List<ResourceRow> rows, String emptyText,
                                 int x, int y, int width, int height, int mouseX, int mouseY) {
        if (rows.isEmpty()) {
            graphics.drawString(font, emptyText, x + 4, y + 6, VanillaGuiStyle.TEXT_SUB, false);
            return 0;
        }
        int total = rows.size();
        int rowY = y;
        int bottom = y + height;
        for (int i = scroll; i < total && rowY < bottom; i++) {
            ResourceRow row = rows.get(i);
            ResourceKey key = row.resource();
            int hitH = Math.min(ROW_HEIGHT, bottom - rowY);
            boolean hovered = inside(mouseX, mouseY, x, rowY, width, hitH);
            if (hovered) {
                hoveredResource = key;
            }
            drawRowBase(graphics, x, rowY, width, i, hovered);
            VanillaGuiStyle.drawInsetSlot(graphics, x + 2, rowY + 1);
            ResourceIconRenderer.render(graphics, key, x + 3, rowY + 2, 1.0f);
            if (hovered) {
                graphics.fill(RenderType.guiOverlay(), x + 3, rowY + 2, x + 19, rowY + 18, VanillaGuiStyle.SLOT_HOVER);
            }
            drawRowName(graphics, row.name(), x + 24, rowY + 6, hovered);
            int right = x + width - 4;
            for (int col = row.values().length - 1; col >= 0; col--) {
                String value = row.values()[col];
                graphics.drawString(font, value, right - font.width(value), rowY + 6, row.colors()[col], false);
                right -= row.columnWidths()[col] + 8;
            }

            addHotspot(x, rowY, width, hitH,
                    () -> focusResourceNode(graph, key),
                    () -> ViewerNavigationBridge.showRecipes(key));
            rowY += ROW_HEIGHT;
        }
        return total;
    }

    private void drawStockHeader(GuiGraphics graphics, ModalCache c, int x, int y, int width) {
        graphics.drawString(font, c.stockSourceLine, x + 4, y + 4, VanillaGuiStyle.TEXT, false);
        int right = x + width - 4;
        for (int col = c.stockColumnLabels.length - 1; col >= 0; col--) {
            String label = c.stockColumnLabels[col];
            graphics.drawString(font, label, right - font.width(label), y + 4, VanillaGuiStyle.TEXT_SUB, false);
            right -= c.stockColumnWidths[col] + 8;
        }
    }

    private int drawMachineRows(GuiGraphics graphics, FlowGraph graph, ModalCache c,
                                int x, int y, int width, int height, int mouseX, int mouseY) {
        if (c.machineRows.isEmpty()) {
            graphics.drawString(font, c.machinesEmpty, x + 4, y + 6, VanillaGuiStyle.TEXT_SUB, false);
            return 0;
        }
        int total = c.machineRows.size();
        int rowY = y;
        int bottom = y + height;
        for (int i = scroll; i < total && rowY < bottom; i++) {
            MachineRow row = c.machineRows.get(i);
            ResourceKey machineKey = row.machineKey();
            int hitH = Math.min(ROW_HEIGHT, bottom - rowY);
            boolean hovered = inside(mouseX, mouseY, x, rowY, width, hitH);
            if (hovered && machineKey != null) {
                hoveredResource = machineKey;
            }
            drawRowBase(graphics, x, rowY, width, i, hovered);
            int textStartX = x + 4;
            if (machineKey != null) {
                VanillaGuiStyle.drawInsetSlot(graphics, x + 2, rowY + 1);
                ResourceIconRenderer.render(graphics, machineKey, x + 3, rowY + 2, 1.0f);
                if (hovered) {
                    graphics.fill(x + 3, rowY + 2, x + 19, rowY + 18, VanillaGuiStyle.SLOT_HOVER);
                }
                textStartX = x + 24;
            }
            drawRowName(graphics, row.label(), textStartX, rowY + 6, hovered);

            // Row: left = select the node using this machine and move the camera (§3.3),
            // right = machine recipe. Inline buttons keep recipe / chart one click away.
            Runnable focus = row.focusNodeId() == null ? null : () -> focusNode(row.focusNodeId());
            if (machineKey != null) {
                int chartX = x + width - c.chartBtnW - 2;
                int recipeX = chartX - c.recipeBtnW - 2;
                boolean rHover = inside(mouseX, mouseY, recipeX, rowY + 3, c.recipeBtnW, 14);
                boolean cHover = inside(mouseX, mouseY, chartX, rowY + 3, c.chartBtnW, 14);
                VanillaGuiStyle.drawBevelButton(graphics, font, recipeX, rowY + 3, c.recipeBtnW, 14,
                        rHover ? VanillaGuiStyle.ButtonState.HOVER : VanillaGuiStyle.ButtonState.NORMAL,
                        c.machineRecipeLabel);
                VanillaGuiStyle.drawBevelButton(graphics, font, chartX, rowY + 3, c.chartBtnW, 14,
                        cHover ? VanillaGuiStyle.ButtonState.HOVER : VanillaGuiStyle.ButtonState.NORMAL,
                        c.machineChartLabel);
                int btnHitH = Math.min(14, bottom - (rowY + 3));
                if (btnHitH > 0) {
                    addHotspot(recipeX, rowY + 3, c.recipeBtnW, btnHitH, () -> openMachineRecipe(machineKey), null);
                    addHotspot(chartX, rowY + 3, c.chartBtnW, btnHitH, () -> openMachineChart(machineKey), null);
                }
                addHotspot(x, rowY, Math.max(1, recipeX - x - 2), hitH, focus,
                        () -> openMachineRecipe(machineKey));
            } else {
                addHotspot(x, rowY, width, hitH, focus, null);
            }
            rowY += ROW_HEIGHT;
        }
        return total;
    }

    private int drawTotalsRows(GuiGraphics graphics, ModalCache c, int x, int y, int width, int height) {
        int total = c.totalRows.size();
        int rowY = y;
        int bottom = y + height;
        for (int i = scroll; i < total && rowY < bottom; i++) {
            TotalRow row = c.totalRows.get(i);
            if ((i & 1) == 0) {
                graphics.fill(x, rowY, x + width, rowY + ROW_HEIGHT, VanillaGuiStyle.ROW_STRIPE);
            }
            if (row.warning()) {
                graphics.drawString(font, row.value(), x + 4, rowY + 6, VanillaGuiStyle.TEXT_BAD, false);
            } else {
                graphics.drawString(font, row.label(), x + 4, rowY + 6, VanillaGuiStyle.TEXT, false);
                graphics.drawString(font, row.value(), x + width - row.valueW() - 4, rowY + 6,
                        VanillaGuiStyle.TEXT, false);
            }
            rowY += ROW_HEIGHT;
        }
        return total;
    }

    // --- Helpers ----------------------------------------------------------------------------

    private void drawRowBase(GuiGraphics graphics, int x, int y, int width, int rowIndex, boolean hovered) {
        if ((rowIndex & 1) == 0) {
            graphics.fill(x, y, x + width, y + ROW_HEIGHT, VanillaGuiStyle.ROW_STRIPE);
        }
        if (hovered) {
            graphics.fill(x, y, x + width, y + ROW_HEIGHT, 0x26FFFFFF);
        }
    }

    private void drawRowName(GuiGraphics graphics, String name, int x, int y, boolean hovered) {
        // The list face is SLOT grey, so names use the unshadowed panel TEXT colour (§3.2).
        if (hovered) {
            graphics.drawString(font, Component.literal(name).withStyle(ChatFormatting.UNDERLINE),
                    x, y, VanillaGuiStyle.TEXT, false);
        } else {
            graphics.drawString(font, name, x, y, VanillaGuiStyle.TEXT, false);
        }
    }

    private void selectTab(int tab) {
        if (!isTabEnabled(tab)) {
            return;
        }
        session.setSummaryTab(tab);
        scroll = 0;
    }

    private void focusResourceNode(FlowGraph graph, ResourceKey resource) {
        for (FlowNode node : graph.nodes().values()) {
            if (resource.equals(node.primaryResource())) {
                focusNode(node.nodeId());
                return;
            }
        }
    }

    /**
     * Selects {@code nodeId}, moves the camera to it and closes the modal unless Shift is held.
     */
    private void focusNode(String nodeId) {
        session.setSelectedNodeId(nodeId);
        ChartLayout layout = session.layout();
        if (layout != null) {
            NodeLayout nl = layout.nodes().get(nodeId);
            if (nl != null) {
                onFocusNode.accept(nl);
            }
        }
        if (!Screen.hasShiftDown()) {
            close();
        }
    }

    private void openMachineRecipe(ResourceKey machineKey) {
        if (!ViewerNavigationBridge.showRecipes(machineKey)) {
            statusSink.accept(tr("screen.mekaflow.status.no_machine_recipe"));
        }
    }

    private void openMachineChart(ResourceKey machineKey) {
        close();
        session.navigateTo(machineKey, ChartDirection.UPSTREAM);
        onChartNavigated.run();
    }

    private void updateScrollFromMouse(double mouseY) {
        if (maxScroll <= 0 || listH <= 4) {
            scroll = 0;
            return;
        }
        int range = Math.max(1, (listH - 2) - thumbH);
        double thumbTop = mouseY - scrollGrabOffset - (listY + 1);
        double ratio = Math.max(0.0d, Math.min(1.0d, thumbTop / range));
        scroll = clamp((int) Math.round(ratio * maxScroll), 0, maxScroll);
    }

    private void addHotspot(int x, int y, int width, int height,
                            @Nullable Runnable action, @Nullable Runnable rightAction) {
        if (height > 0) {
            hotspots.add(new Hotspot(x, y, width, height, action, rightAction));
        }
    }

    // --- Cache (§6.3) ------------------------------------------------------------------------

    private ModalCache cacheFor(@Nullable FlowGraph graph, int tabW) {
        Language language = Language.getInstance();
        boolean stockDiff = session.stockDiffEnabled();
        long stockStamp = ClientStockCache.lastUpdatedEpochMs();
        ModalCache c = cache;
        if (c != null && c.graph == graph && c.language == language && c.stockDiff == stockDiff
                && c.stockStamp == stockStamp && c.modalW == modalW && c.tabW == tabW) {
            return c;
        }
        c = buildCache(graph, language, stockDiff, stockStamp, tabW);
        cache = c;
        return c;
    }

    private ModalCache buildCache(@Nullable FlowGraph graph, Language language, boolean stockDiff,
                                  long stockStamp, int tabW) {
        ModalCache c = new ModalCache(graph, language, stockDiff, stockStamp, modalW, tabW);
        int rowW = listW - 4;

        for (int i = 0; i < TAB_KEYS.length; i++) {
            c.tabNames[i] = tr(TAB_KEYS[i]);
            c.tabLabels[i] = VanillaGuiStyle.fit(font, c.tabNames[i], Math.max(8, tabW - 24));
        }
        c.meUnavailable = Component.translatable("screen.mekaflow.me_unavailable");
        c.noChart = tr("screen.mekaflow.summary.no_chart");
        c.rawEmpty = tr("screen.mekaflow.summary.raw_empty");
        c.stockEmpty = tr("screen.mekaflow.summary.stock_empty");
        c.machinesEmpty = tr("screen.mekaflow.summary.machines_empty");
        c.machineRecipeLabel = tr("screen.mekaflow.summary.machine.recipe");
        c.machineChartLabel = tr("screen.mekaflow.summary.machine.chart");
        c.recipeBtnW = Math.max(36, font.width(c.machineRecipeLabel) + 8);
        c.chartBtnW = Math.max(40, font.width(c.machineChartLabel) + 8);

        String modeName = switch (session.calculationMode()) {
            case BATCH -> tr("screen.mekaflow.mode.batch");
            case THROUGHPUT_PER_SECOND -> tr("screen.mekaflow.mode.per_sec");
            case THROUGHPUT_PER_MINUTE -> tr("screen.mekaflow.mode.per_min");
        };
        String target = QuantityFormatter.formatCount(session.targetQuantity());
        for (int i = 0; i < TAB_KEYS.length; i++) {
            c.titles[i] = VanillaGuiStyle.fit(font, Component.translatable("screen.mekaflow.summary.title_meta",
                    c.tabNames[i], target, modeName).getString(), modalW - 30);
        }

        if (graph != null) {
            GraphSummary summary = graph.summary();
            buildRawRows(c, summary, stockDiff, rowW);
            buildStockRows(c, graph, summary, rowW);
            buildMachineRows(c, graph, summary, rowW);
            buildTotalRows(c, graph, summary, rowW);
        }

        int[] counts = {c.rawRows.size(), c.stockRows.size(), c.machineRows.size(), c.totalRows.size()};
        String footerKey = modalW < 340 ? "screen.mekaflow.summary.footer_short" : "screen.mekaflow.summary.footer";
        for (int i = 0; i < TAB_KEYS.length; i++) {
            c.footers[i] = VanillaGuiStyle.fit(font,
                    Component.translatable(footerKey, counts[i]).getString(), modalW - 14);
        }
        return c;
    }

    /**
     * §3.2 colours: shortage {@code TEXT_BAD}, covered by ME {@code TEXT_GOOD}, otherwise {@code TEXT}.
     */
    private void buildRawRows(ModalCache c, GraphSummary summary, boolean stockDiff, int rowW) {
        List<ResourceRow> rows = new ArrayList<>();
        for (ResourceKey key : sortedKeys(summary.netRawMaterials().keySet())) {
            BigRational remaining = summary.netRawMaterials().get(key);
            String amount = MachineResourceResolver.formatAmount(key, remaining);
            int amountW = font.width(amount);
            int color;
            if (stockDiff && remaining.isPositive()) {
                color = VanillaGuiStyle.TEXT_BAD;
            } else if (summary.consumedStock().containsKey(key)) {
                color = VanillaGuiStyle.TEXT_GOOD;
            } else {
                color = VanillaGuiStyle.TEXT;
            }
            String name = VanillaGuiStyle.fit(font, key.displayName(), Math.max(24, rowW - 28 - amountW));
            rows.add(new ResourceRow(key, name, new String[]{amount}, new int[]{color}, new int[]{amountW}));
        }
        c.rawRows = rows;
    }

    /**
     * ME stock tab: {@code stock / need / shortage} for every raw material and every resource taken
     * from stock. Need is the summed gross demand of the resource's nodes; shortage is
     * {@code max(0, need - stock)}.
     */
    private void buildStockRows(ModalCache c, FlowGraph graph, GraphSummary summary, int rowW) {
        String sourceKey = "screen.mekaflow.summary.stock_source."
                + ClientStockCache.source().name().toLowerCase(Locale.ROOT);
        String stamp = c.stockStamp > 0L
                ? CLOCK.format(Instant.ofEpochMilli(c.stockStamp))
                : tr("screen.mekaflow.summary.stock_never");
        String[] labels = {
                tr("screen.mekaflow.summary.col.stock"),
                tr("screen.mekaflow.summary.col.need"),
                tr("screen.mekaflow.summary.col.short")
        };

        Map<ResourceKey, BigRational> need = new HashMap<>();
        for (FlowNode node : graph.nodes().values()) {
            if (node.kind() == NodeKind.CATALYST || node.kind() == NodeKind.DERIVATIVE) {
                continue;
            }
            need.merge(node.primaryResource(), node.grossRequired(), BigRational::add);
        }
        Map<ResourceKey, BigRational> stock = ClientStockCache.buildEffectiveStock(
                session.settings().includeInventory(), session.settings().includeMe());

        Set<ResourceKey> keys = new LinkedHashSet<>(summary.netRawMaterials().keySet());
        keys.addAll(summary.consumedStock().keySet());
        int[] colW = new int[3];
        for (int i = 0; i < 3; i++) {
            colW[i] = font.width(labels[i]);
        }
        boolean throughput = session.calculationMode().isThroughput();
        List<String[]> values = new ArrayList<>();
        List<int[]> colors = new ArrayList<>();
        List<ResourceKey> ordered = sortedKeys(keys);
        for (ResourceKey key : ordered) {
            BigRational have = stock.getOrDefault(key, BigRational.ZERO);
            BigRational req = need.getOrDefault(key, summary.netRawMaterials().getOrDefault(key, BigRational.ZERO));
            BigRational shortage = req.subtract(have);
            if (!shortage.isPositive()) {
                shortage = BigRational.ZERO;
            }
            // Throughput mode disables stock deduction; avoid contradicting totals with red shortage
            String[] v = {
                    MachineResourceResolver.formatAmount(key, have),
                    MachineResourceResolver.formatAmount(key, req),
                    throughput ? "-" : MachineResourceResolver.formatAmount(key, shortage)
            };
            int[] col = {
                    VanillaGuiStyle.TEXT,
                    VanillaGuiStyle.TEXT,
                    throughput
                            ? VanillaGuiStyle.TEXT_SUB
                            : (shortage.isPositive() ? VanillaGuiStyle.TEXT_BAD : VanillaGuiStyle.TEXT_GOOD)
            };
            for (int i = 0; i < 3; i++) {
                colW[i] = Math.max(colW[i], font.width(v[i]));
            }
            values.add(v);
            colors.add(col);
        }
        int columnsW = colW[0] + colW[1] + colW[2] + 16;
        List<ResourceRow> rows = new ArrayList<>();
        for (int i = 0; i < ordered.size(); i++) {
            ResourceKey key = ordered.get(i);
            String name = VanillaGuiStyle.fit(font, key.displayName(), Math.max(24, rowW - 28 - columnsW));
            rows.add(new ResourceRow(key, name, values.get(i), colors.get(i), colW));
        }
        c.stockRows = rows;
        c.stockColumnLabels = labels;
        c.stockColumnWidths = colW;
        c.stockSourceLine = VanillaGuiStyle.fit(font,
                Component.translatable("screen.mekaflow.summary.stock_source", tr(sourceKey), stamp).getString(),
                Math.max(24, rowW - 12 - columnsW));
    }

    private void buildMachineRows(ModalCache c, FlowGraph graph, GraphSummary summary, int rowW) {
        List<MachineRow> rows = new ArrayList<>();
        int buttonsAreaW = c.recipeBtnW + c.chartBtnW + 4;
        for (MachineRequirement machine : summary.requiredMachines()) {
            ResourceKey machineKey = MachineResourceResolver.resolveForRequirement(graph, machine);
            String label = machine.machineDisplayName()
                    + " [" + MachineResourceResolver.tierName(machine.tier()) + "] ×" + machine.ceilingMachines()
                    + "  " + QuantityFormatter.formatEnergyPerTick(machine.activeFePerTick());
            int textStart = machineKey != null ? 24 : 4;
            int textMaxW = Math.max(32, rowW - textStart - (machineKey != null ? buttonsAreaW + 6 : 4));
            rows.add(new MachineRow(machineKey, VanillaGuiStyle.fit(font, label, textMaxW),
                    firstNodeUsing(graph, machine)));
        }
        c.machineRows = rows;
    }

    /**
     * The first production node of the requirement's machine category, preferring the same tier.
     */
    @Nullable
    private static String firstNodeUsing(FlowGraph graph, MachineRequirement machine) {
        String sameCategory = null;
        for (FlowNode node : graph.nodes().values()) {
            if (node.recipe() == null || !Objects.equals(node.recipe().categoryId(), machine.categoryId())) {
                continue;
            }
            if (Objects.equals(node.appliedTier(), machine.tier())) {
                return node.nodeId();
            }
            if (sameCategory == null) {
                sameCategory = node.nodeId();
            }
        }
        return sameCategory;
    }

    private void buildTotalRows(ModalCache c, FlowGraph graph, GraphSummary summary, int rowW) {
        List<String[]> pairs = new ArrayList<>(10);
        pairs.add(new String[]{tr("screen.mekaflow.summary.total_fe"),
                QuantityFormatter.formatEnergy(summary.totalFe())});
        pairs.add(new String[]{tr("screen.mekaflow.summary.peak_fe"),
                QuantityFormatter.formatEnergyPerTick(summary.peakFePerTick())});
        pairs.add(new String[]{tr("screen.mekaflow.summary.critical_path"),
                QuantityFormatter.formatDurationTicks(summary.criticalPathTicks())});
        pairs.add(new String[]{tr("screen.mekaflow.summary.total_work"),
                QuantityFormatter.formatDurationTicks(summary.totalWorkTicks())});
        FlowNode bottleneck = slowestStep(graph);
        if (bottleneck != null && bottleneck.recipe() != null) {
            pairs.add(new String[]{tr("screen.mekaflow.summary.bottleneck"),
                    bottleneck.recipe().machineDisplayName() + " · " + bottleneck.primaryResource().displayName()
                            + " · " + QuantityFormatter.formatDurationTicks(bottleneck.nodeDurationTicks())});
        }
        pairs.add(new String[]{Component.translatable("screen.mekaflow.summary.byproducts",
                summary.surplusByproducts().size()).getString(), preview(summary.surplusByproducts())});
        pairs.add(new String[]{Component.translatable("screen.mekaflow.summary.recycled",
                summary.recycledLoopFlows().size()).getString(), preview(summary.recycledLoopFlows())});
        pairs.add(new String[]{Component.translatable("screen.mekaflow.summary.catalysts",
                summary.catalystsRequired().size()).getString(), preview(summary.catalystsRequired())});
        pairs.add(new String[]{tr("screen.mekaflow.summary.unknown"),
                Integer.toString(summary.unknownProcessNodeCount())});

        List<TotalRow> rows = new ArrayList<>();
        for (String[] pair : pairs) {
            int valW = Math.min(rowW / 2, font.width(pair[1]));
            String k = VanillaGuiStyle.fit(font, pair[0], Math.max(24, rowW - valW - 14));
            String v = VanillaGuiStyle.fit(font, pair[1], Math.max(24, rowW - font.width(k) - 14));
            rows.add(new TotalRow(k, v, font.width(v), false));
        }
        int warningW = Math.max(40, rowW - 8);
        for (String warning : summary.warnings()) {
            String localized = localizeWarning(warning);
            List<FormattedText> lines = font.getSplitter().splitLines(localized, warningW, Style.EMPTY);
            if (lines.isEmpty()) {
                rows.add(new TotalRow("", VanillaGuiStyle.fit(font, localized, warningW), 0, true));
            } else {
                for (FormattedText line : lines) {
                    rows.add(new TotalRow("", line.getString(), 0, true));
                }
            }
        }
        c.totalRows = rows;
    }

    private static String localizeWarning(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        final String conversionSuffix = " is only produced through conversion loops back to itself; treated as a raw material.";
        if (raw.endsWith(conversionSuffix)) {
            String name = raw.substring(0, raw.length() - conversionSuffix.length());
            return Component.translatable("screen.mekaflow.warning.conversion_loop", name).getString();
        }
        final String cyclePrefix = "Detected cyclic dependency involving ";
        final String cycleSuffix = "; marked as feedback loop.";
        if (raw.startsWith(cyclePrefix) && raw.endsWith(cycleSuffix)) {
            String name = raw.substring(cyclePrefix.length(), raw.length() - cycleSuffix.length());
            return Component.translatable("screen.mekaflow.warning.feedback_cycle", name).getString();
        }
        final String unknownSuffix = " process node(s) have unknown FE/time metadata (treated as 0 unless overridden).";
        if (raw.endsWith(unknownSuffix)) {
            String count = raw.substring(0, raw.length() - unknownSuffix.length());
            return Component.translatable("screen.mekaflow.warning.unknown_process", count).getString();
        }
        if ("ME stock deduction is disabled in throughput mode because steady-state rates ignore initial stock.".equals(raw)) {
            return tr("screen.mekaflow.warning.stock_disabled_throughput");
        }
        if ("Byproduct reuse did not settle; byproducts are not offset in this chart.".equals(raw)) {
            return tr("screen.mekaflow.warning.byproduct_unsettled");
        }
        return raw;
    }

    /**
     * Bottleneck step (§3.2): the production node with the longest single-step duration.
     */
    @Nullable
    private static FlowNode slowestStep(FlowGraph graph) {
        FlowNode slowest = null;
        for (FlowNode node : graph.nodes().values()) {
            if (node.kind() != NodeKind.PRODUCTION || node.recipe() == null
                    || !node.nodeDurationTicks().isPositive()) {
                continue;
            }
            if (slowest == null || node.nodeDurationTicks().compareTo(slowest.nodeDurationTicks()) > 0) {
                slowest = node;
            }
        }
        return slowest;
    }

    private static List<ResourceKey> sortedKeys(Set<ResourceKey> keys) {
        List<ResourceKey> sorted = new ArrayList<>(keys);
        sorted.sort((left, right) -> left.displayName().compareToIgnoreCase(right.displayName()));
        return sorted;
    }

    private static String preview(Map<ResourceKey, BigRational> resources) {
        if (resources.isEmpty()) {
            return tr("screen.mekaflow.summary.none");
        }
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (ResourceKey key : sortedKeys(resources.keySet())) {
            if (shown >= 2) {
                sb.append(" (+").append(resources.size() - shown).append(')');
                break;
            }
            if (shown > 0) {
                sb.append(", ");
            }
            sb.append(key.displayName()).append(' ')
                    .append(MachineResourceResolver.formatAmount(key, resources.get(key)));
            shown++;
        }
        return sb.toString();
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

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static boolean inside(double mouseX, double mouseY, int x, int y, int width, int height) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    private record Hotspot(int x, int y, int width, int height,
                           @Nullable Runnable action, @Nullable Runnable rightAction) {
    }

    /**
     * One list row: icon, fitted name and right-aligned value columns (rightmost last).
     */
    private record ResourceRow(ResourceKey resource, String name, String[] values, int[] colors,
                               int[] columnWidths) {
    }

    private record MachineRow(@Nullable ResourceKey machineKey, String label, @Nullable String focusNodeId) {
    }

    private record TotalRow(String label, String value, int valueW, boolean warning) {
    }

    private static final class ModalCache {
        @Nullable
        final FlowGraph graph;
        final Language language;
        final boolean stockDiff;
        final long stockStamp;
        final int modalW;
        final int tabW;

        final String[] tabNames = new String[TAB_KEYS.length];
        final String[] tabLabels = new String[TAB_KEYS.length];
        final String[] titles = new String[TAB_KEYS.length];
        final String[] footers = new String[TAB_KEYS.length];
        Component meUnavailable = Component.empty();
        String noChart = "";
        String rawEmpty = "";
        String stockEmpty = "";
        String machinesEmpty = "";
        String machineRecipeLabel = "";
        String machineChartLabel = "";
        int recipeBtnW;
        int chartBtnW;

        List<ResourceRow> rawRows = List.of();
        List<ResourceRow> stockRows = List.of();
        String stockSourceLine = "";
        String[] stockColumnLabels = new String[0];
        int[] stockColumnWidths = new int[0];
        List<MachineRow> machineRows = List.of();
        List<TotalRow> totalRows = List.of();

        ModalCache(@Nullable FlowGraph graph, Language language, boolean stockDiff, long stockStamp,
                   int modalW, int tabW) {
            this.graph = graph;
            this.language = language;
            this.stockDiff = stockDiff;
            this.stockStamp = stockStamp;
            this.modalW = modalW;
            this.tabW = tabW;
        }
    }
}
