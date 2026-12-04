package com.mekaflow.neoforge.client.ui;

import com.mekaflow.core.graph.EdgeKind;
import com.mekaflow.core.graph.FlowNode;
import com.mekaflow.core.graph.NodeKind;
import com.mekaflow.core.model.AccuracyLevel;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;

import java.util.List;

/**
 * Minecraft vanilla GUI palette and pixel-bevel drawing primitives.
 *
 * <p>All shapes are drawn solely with {@link GuiGraphics#fill} so callers can batch geometry
 * cleanly without extra textures, shaders, or intermediate flushes.</p>
 */
public final class VanillaGuiStyle {

    // --- Panel & slot -----------------------------------------------------------------------
    public static final int BORDER = 0xFF000000;
    public static final int PANEL = 0xFFC6C6C6;
    public static final int PANEL_HI = 0xFFFFFFFF;
    public static final int PANEL_SH = 0xFF555555;
    public static final int TAB_INACTIVE = 0xFFA8A8A8;

    public static final int SLOT = 0xFF8B8B8B;
    public static final int SLOT_SH = 0xFF373737;
    public static final int SLOT_HI = 0xFFFFFFFF;
    public static final int SLOT_HOVER = 0x80FFFFFF;

    public static final int DIVIDER_DARK = 0xFF8B8B8B;
    public static final int DIVIDER_LIGHT = 0xFFFFFFFF;

    // --- Text -------------------------------------------------------------------------------
    public static final int TEXT = 0xFF404040;
    public static final int TEXT_SUB = 0xFF555555;
    public static final int TEXT_DISABLED = 0xFFA0A0A0;
    public static final int TEXT_BTN = 0xFFFFFFFF;
    public static final int TEXT_BTN_HOVER = 0xFFFFFFA0;
    public static final int TEXT_ON_DARK = 0xFFE0E0E0;
    public static final int TEXT_GOOD = 0xFF1E7A1E;
    public static final int TEXT_BAD = 0xFFB02020;
    public static final int TEXT_TITLE = 0xFF404040;

    // --- Bevel buttons ----------------------------------------------------------------------
    public static final int BTN_NORMAL_FILL = 0xFF6F6F6F;
    public static final int BTN_NORMAL_HI = 0xFFAAAAAA;
    public static final int BTN_NORMAL_SH = 0xFF3C3C3C;

    public static final int BTN_HOVER_FILL = 0xFF7C7C7C;
    public static final int BTN_HOVER_HI = 0xFFBDBDBD;
    public static final int BTN_HOVER_SH = 0xFF464646;
    public static final int BTN_HOVER_BORDER = 0xFFFFFFFF;

    public static final int BTN_ACTIVE_FILL = 0xFF4E4E4E;
    public static final int BTN_ACTIVE_HI = 0xFF3C3C3C;
    public static final int BTN_ACTIVE_SH = 0xFF8A8A8A;

    public static final int BTN_DISABLED_FILL = 0xFF2E2E2E;
    public static final int BTN_DISABLED_HI = 0xFF3A3A3A;
    public static final int BTN_DISABLED_SH = 0xFF262626;

    // --- Canvas -----------------------------------------------------------------------------
    public static final int CANVAS_BG = 0xFF1B1B1B;
    public static final int CANVAS_GRID_MINOR = 0xFF242424;
    public static final int CANVAS_GRID_MAJOR = 0xFF2E2E2E;
    public static final int CANVAS_FRAME_IN = 0xFF0A0A0A;

    // --- Node accents & fills ---------------------------------------------------------------
    public static final int NODE_ROOT_ACCENT = 0xFFFFAA00;
    public static final int NODE_ROOT_FILL = 0xFFD6CFB4;
    public static final int NODE_PROD_ACCENT = 0xFF4A7BD0;
    public static final int NODE_RAW_ACCENT = 0xFF8B5A2B;
    public static final int NODE_STOCK_ACCENT = 0xFF3AA33A;
    public static final int NODE_STOCK_FILL = 0xFFB6CFB0;
    public static final int NODE_CATALYST_ACCENT = 0xFFA04CC0;
    public static final int NODE_DERIV_ACCENT = 0xFF2FA8A8;
    public static final int NODE_COLLAPSED_ACCENT = 0xFF707070;
    public static final int NODE_COLLAPSED_FILL = 0xFFA8A8A8;
    public static final int NODE_IDLE_ACCENT = 0xFF8C8C8C;
    public static final int NODE_IDLE_FILL = 0xFFB4B4B4;

    public static final int NODE_OUTLINE_SELECTED = 0xFFFFFFFF;
    public static final int NODE_OUTLINE_HOVER = 0xFFFFFFA0;
    public static final int NODE_OUTLINE_SEARCH = 0xFFFFFF55;

    // --- Edges ------------------------------------------------------------------------------
    public static final int EDGE_MATERIAL = 0xFFB8B8B8;
    public static final int EDGE_CATALYST = 0xFFC77DDB;
    public static final int EDGE_FEEDBACK = 0xFFFFD24A;
    public static final int EDGE_DERIVATIVE = 0xFF4FD8D8;
    public static final int EDGE_SELECTED = 0xFFFFFFFF;

    // --- Badges, overlays, toasts, minimap --------------------------------------------------
    public static final int BADGE_BG = 0xFF373737;
    public static final int BADGE_TEXT = 0xFFFFFF55;
    public static final int BADGE_WARN_BG = 0xFF5A1010;
    public static final int BADGE_WARN_TEXT = 0xFFFF5555;
    public static final int BADGE_UG_BG = 0xFF1F3A66;
    public static final int BADGE_UG_TEXT = 0xFF9FC4FF;
    public static final int BADGE_DEPTH_BG = 0xFF404040;
    public static final int BADGE_DEPTH_TEXT = 0xFFFFFFFF;

    public static final int SCRIM = 0x88000000;
    public static final int ROW_STRIPE = 0x10000000;
    public static final int DROPDOWN_HOVER = 0xFFA8A8A8;

    public static final int TOAST_INFO = 0xFF4A7BD0;
    public static final int TOAST_OK = 0xFF3AA33A;
    public static final int TOAST_WARN = 0xFFE0A020;
    public static final int TOAST_ERR = 0xFFC03030;

    public static final int MINIMAP_PAPER = 0xFFDCCBA6;
    public static final int MINIMAP_INK = 0xFF6B5636;
    public static final int MINIMAP_VIEW = 0xFFB02020;

    public enum ButtonState {
        NORMAL,
        HOVER,
        ACTIVE,
        DISABLED
    }

    private VanillaGuiStyle() {
    }

    /**
     * Draws a classic Minecraft rounded-corner raised stone panel.
     */
    public static void drawPanel(GuiGraphics graphics, int x, int y, int width, int height) {
        drawPanel(graphics, x, y, width, height, PANEL);
    }

    public static void drawPanel(GuiGraphics graphics, int x, int y, int width, int height, int fill) {
        if (width < 4 || height < 4) {
            return;
        }
        int x2 = x + width;
        int y2 = y + height;

        // Rounded outer border (1px, skipping the 4 corner pixels)
        graphics.fill(x + 1, y, x2 - 1, y + 1, BORDER);
        graphics.fill(x + 1, y2 - 1, x2 - 1, y2, BORDER);
        graphics.fill(x, y + 1, x + 1, y2 - 1, BORDER);
        graphics.fill(x2 - 1, y + 1, x2, y2 - 1, BORDER);

        // Interior face
        graphics.fill(x + 1, y + 1, x2 - 1, y2 - 1, fill);

        // Inner bevel
        if (width >= 6 && height >= 6) {
            graphics.fill(x + 1, y + 1, x2 - 2, y + 2, PANEL_HI);
            graphics.fill(x + 1, y + 1, x + 2, y2 - 2, PANEL_HI);
            graphics.fill(x + 2, y2 - 2, x2 - 1, y2 - 1, PANEL_SH);
            graphics.fill(x2 - 2, y + 2, x2 - 1, y2 - 1, PANEL_SH);
            // Corner intersections stay neutral fill colour
            graphics.fill(x2 - 2, y + 1, x2 - 1, y + 2, fill);
            graphics.fill(x + 1, y2 - 2, x + 2, y2 - 1, fill);
        }
    }

    /**
     * Draws an 18x18 vanilla recessed item slot.
     */
    public static void drawInsetSlot(GuiGraphics graphics, int x, int y) {
        drawInsetArea(graphics, x, y, 18, 18);
    }

    /**
     * Draws an arbitrary-size vanilla recessed container area.
     */
    public static void drawInsetArea(GuiGraphics graphics, int x, int y, int width, int height) {
        if (width < 2 || height < 2) {
            return;
        }
        int x2 = x + width;
        int y2 = y + height;
        graphics.fill(x, y, x2, y2, SLOT);
        graphics.fill(x, y, x2 - 1, y + 1, SLOT_SH);
        graphics.fill(x, y, x + 1, y2 - 1, SLOT_SH);
        graphics.fill(x + 1, y2 - 1, x2, y2, SLOT_HI);
        graphics.fill(x2 - 1, y + 1, x2, y2, SLOT_HI);
    }

    /**
     * Draws a vanilla-styled stone bevel button background without text.
     */
    public static void drawBevelButtonBg(GuiGraphics graphics, int x, int y, int width, int height,
                                         ButtonState state) {
        if (width < 4 || height < 4) {
            return;
        }
        int fill;
        int hi;
        int sh;
        int border;
        switch (state) {
            case HOVER -> {
                fill = BTN_HOVER_FILL;
                hi = BTN_HOVER_HI;
                sh = BTN_HOVER_SH;
                border = BTN_HOVER_BORDER;
            }
            case ACTIVE -> {
                fill = BTN_ACTIVE_FILL;
                hi = BTN_ACTIVE_HI;
                sh = BTN_ACTIVE_SH;
                border = BORDER;
            }
            case DISABLED -> {
                fill = BTN_DISABLED_FILL;
                hi = BTN_DISABLED_HI;
                sh = BTN_DISABLED_SH;
                border = BORDER;
            }
            default -> {
                fill = BTN_NORMAL_FILL;
                hi = BTN_NORMAL_HI;
                sh = BTN_NORMAL_SH;
                border = BORDER;
            }
        }
        int x2 = x + width;
        int y2 = y + height;
        graphics.fill(x, y, x2, y2, border);
        graphics.fill(x + 1, y + 1, x2 - 1, y2 - 1, fill);
        graphics.fill(x + 1, y + 1, x2 - 2, y + 2, hi);
        graphics.fill(x + 1, y + 1, x + 2, y2 - 2, hi);
        graphics.fill(x + 2, y2 - 2, x2 - 1, y2 - 1, sh);
        graphics.fill(x2 - 2, y + 2, x2 - 1, y2 - 1, sh);
    }

    /**
     * Draws a vanilla-styled stone bevel button with centered shadowed text.
     */
    public static void drawBevelButton(GuiGraphics graphics, Font font,
                                       int x, int y, int width, int height,
                                       ButtonState state, String label) {
        drawBevelButtonBg(graphics, x, y, width, height, state);
        if (label != null && !label.isEmpty() && width > 4) {
            int textColor = switch (state) {
                case HOVER, ACTIVE -> TEXT_BTN_HOVER;
                case DISABLED -> TEXT_DISABLED;
                default -> TEXT_BTN;
            };
            String fitted = fit(font, label, width - 6);
            int tx = x + (width - font.width(fitted)) / 2;
            int ty = y + (height - font.lineHeight) / 2 + 1;
            graphics.drawString(font, fitted, tx, ty, textColor, true);
        }
    }

    /**
     * Draws a creative-inventory style top tab attached to a panel whose top edge sits at
     * {@code y + height}.
     */
    public static void drawTopTab(GuiGraphics graphics, int x, int y, int width, int height,
                                  boolean selected, boolean hovered, boolean disabled) {
        if (width < 6 || height < 6) {
            return;
        }
        int top = selected ? y : y + 2;
        int bottom = selected ? y + height + 2 : y + height;
        int fill = disabled ? BTN_DISABLED_FILL
                : (selected ? PANEL : (hovered ? 0xFFB8B8B8 : TAB_INACTIVE));
        int hi = disabled ? BTN_DISABLED_HI : PANEL_HI;
        int sh = disabled ? BTN_DISABLED_SH : PANEL_SH;
        int x2 = x + width;

        // Top & side borders (skipping top two corners for vanilla rounding)
        graphics.fill(x + 1, top, x2 - 1, top + 1, BORDER);
        graphics.fill(x, top + 1, x + 1, bottom, BORDER);
        graphics.fill(x2 - 1, top + 1, x2, bottom, BORDER);
        if (!selected) {
            graphics.fill(x, bottom - 1, x2, bottom, BORDER);
        }

        // Fill
        int fillBottom = selected ? bottom : bottom - 1;
        graphics.fill(x + 1, top + 1, x2 - 1, fillBottom, fill);

        // Bevel
        graphics.fill(x + 1, top + 1, x2 - 2, top + 2, hi);
        graphics.fill(x + 1, top + 1, x + 2, fillBottom, hi);
        graphics.fill(x2 - 2, top + 2, x2 - 1, fillBottom, sh);
        graphics.fill(x2 - 2, top + 1, x2 - 1, top + 2, fill);
    }

    /**
     * Draws a left-protruding side tab docked to the right edge of the canvas.
     */
    public static void drawRightSideTab(GuiGraphics graphics, int x, int y, int width, int height,
                                        boolean hovered) {
        if (width < 6 || height < 6) {
            return;
        }
        int x2 = x + width;
        int y2 = y + height;
        int fill = hovered ? 0xFFD4D4D4 : PANEL;

        graphics.fill(x + 1, y, x2, y + 1, BORDER);
        graphics.fill(x + 1, y2 - 1, x2, y2, BORDER);
        graphics.fill(x, y + 1, x + 1, y2 - 1, BORDER);

        graphics.fill(x + 1, y + 1, x2, y2 - 1, fill);
        graphics.fill(x + 1, y + 1, x2, y + 2, PANEL_HI);
        graphics.fill(x + 1, y + 1, x + 2, y2 - 2, PANEL_HI);
        graphics.fill(x + 2, y2 - 2, x2, y2 - 1, PANEL_SH);
        graphics.fill(x + 1, y2 - 2, x + 2, y2 - 1, fill);
    }

    /**
     * Draws a 2px engraved horizontal divider.
     */
    public static void drawDivider(GuiGraphics graphics, int x, int y, int width) {
        if (width <= 0) {
            return;
        }
        graphics.fill(x, y, x + width, y + 1, DIVIDER_DARK);
        graphics.fill(x, y + 1, x + width, y + 2, DIVIDER_LIGHT);
    }

    /**
     * Draws a 2px engraved vertical divider.
     */
    public static void drawVDivider(GuiGraphics graphics, int x, int y, int height) {
        if (height <= 0) {
            return;
        }
        graphics.fill(x, y, x + 1, y + height, DIVIDER_DARK);
        graphics.fill(x + 1, y, x + 2, y + height, DIVIDER_LIGHT);
    }

    /**
     * Draws a compact recessed badge background.
     */
    public static void drawBadgeBg(GuiGraphics graphics, int x, int y, int width, int height, int bg) {
        if (width < 2 || height < 2) {
            return;
        }
        int dark = darken(bg, 0.80f);
        graphics.fill(x, y, x + width, y + height, bg);
        graphics.fill(x, y, x + width, y + 1, dark);
        graphics.fill(x, y, x + 1, y + height, dark);
    }

    /**
     * Draws a compact recessed badge with non-shadowed text.
     */
    public static void drawBadge(GuiGraphics graphics, Font font, int x, int y,
                                 String text, int bg, int fg) {
        if (text == null || text.isEmpty()) {
            return;
        }
        int width = font.width(text) + 4;
        drawBadgeBg(graphics, x, y, width, 10, bg);
        graphics.drawString(font, text, x + 2, y + 1, fg, false);
    }

    /**
     * Draws a vanilla 6px scrollbar track and thumb.
     */
    public static void drawScrollbar(GuiGraphics graphics, int x, int y, int height,
                                     int thumbOffset, int thumbHeight, boolean hovered) {
        if (height < 8) {
            return;
        }
        drawInsetArea(graphics, x, y, 6, height);
        int clampedThumbH = Math.max(15, Math.min(height - 2, thumbHeight));
        int maxOffset = Math.max(0, height - 2 - clampedThumbH);
        int ty = y + 1 + Math.max(0, Math.min(maxOffset, thumbOffset));
        // §1.2: the thumb is the full 6px track width (it covers the track's side bevels).
        int tx = x;
        int tw = 6;
        int face = hovered ? 0xFFDADADA : PANEL;
        graphics.fill(tx, ty, tx + tw, ty + clampedThumbH, face);
        graphics.fill(tx, ty, tx + tw - 1, ty + 1, PANEL_HI);
        graphics.fill(tx, ty, tx + 1, ty + clampedThumbH - 1, PANEL_HI);
        graphics.fill(tx + 1, ty + clampedThumbH - 1, tx + tw, ty + clampedThumbH, PANEL_SH);
        graphics.fill(tx + tw - 1, ty + 1, tx + tw, ty + clampedThumbH, PANEL_SH);
    }

    /**
     * Draws a 10x10 recessed checkbox with an optional green checkmark.
     */
    public static void drawCheckbox(GuiGraphics graphics, Font font, int x, int y,
                                    boolean checked, boolean hovered) {
        drawInsetArea(graphics, x, y, 10, 10);
        if (hovered) {
            graphics.fill(x + 1, y + 1, x + 9, y + 9, 0x40FFFFFF);
        }
        if (checked) {
            graphics.drawString(font, "\u2714", x + 2, y + 1, TEXT_GOOD, false);
        }
    }

    /**
     * Draws a 1px outline around a rectangle.
     */
    public static void drawOutline(GuiGraphics graphics, int left, int top, int right, int bottom,
                                   int color) {
        if (right <= left || bottom <= top) {
            return;
        }
        graphics.fill(left, top, right, top + 1, color);
        graphics.fill(left, bottom - 1, right, bottom, color);
        graphics.fill(left, top, left + 1, bottom, color);
        graphics.fill(right - 1, top, right, bottom, color);
    }

    /**
     * No demand reaches this node because the consumers are covered by stock or byproducts (§5.2③: grey out).
     * Derivative previews never carry demand and are not idle.
     */
    public static boolean isIdle(FlowNode node, boolean root) {
        return !root && node.kind() != NodeKind.DERIVATIVE && !node.grossRequired().isPositive();
    }

    /** The whole demand is covered by recycled byproducts (stock-covered nodes are STOCK_SATISFIED instead). */
    public static boolean isByproductSatisfied(FlowNode node) {
        return node.kind() != NodeKind.STOCK_SATISFIED && node.byproductOffset().isPositive()
                && !node.netRequired().isPositive();
    }

    public static int nodeAccent(FlowNode node, boolean root) {
        if (root) {
            return NODE_ROOT_ACCENT;
        }
        if (isIdle(node, false)) {
            return NODE_IDLE_ACCENT;
        }
        if (isByproductSatisfied(node)) {
            return NODE_STOCK_ACCENT;
        }
        return switch (node.kind()) {
            case STOCK_SATISFIED -> NODE_STOCK_ACCENT;
            case RAW_MATERIAL -> NODE_RAW_ACCENT;
            case CATALYST -> NODE_CATALYST_ACCENT;
            case DERIVATIVE -> NODE_DERIV_ACCENT;
            case COLLAPSED_SUBGRAPH -> NODE_COLLAPSED_ACCENT;
            default -> NODE_PROD_ACCENT;
        };
    }

    public static int nodeFill(FlowNode node, boolean root) {
        if (root) {
            return NODE_ROOT_FILL;
        }
        if (isIdle(node, false)) {
            return NODE_IDLE_FILL;
        }
        if (isByproductSatisfied(node)) {
            return NODE_STOCK_FILL;
        }
        return switch (node.kind()) {
            case STOCK_SATISFIED -> NODE_STOCK_FILL;
            case COLLAPSED_SUBGRAPH -> NODE_COLLAPSED_FILL;
            default -> PANEL;
        };
    }

    public static int nodeBorder(FlowNode node, boolean root) {
        return root ? NODE_ROOT_ACCENT : BORDER;
    }

    public static int edgeColor(EdgeKind kind) {
        if (kind == EdgeKind.FEEDBACK_CYCLE || kind == EdgeKind.BYPRODUCT_REUSE) {
            return EDGE_FEEDBACK;
        }
        if (kind == EdgeKind.CATALYST_LINK) {
            return EDGE_CATALYST;
        }
        if (kind == EdgeKind.DERIVATIVE_FLOW) {
            return EDGE_DERIVATIVE;
        }
        return EDGE_MATERIAL;
    }

    public static int accuracyBadgeBg(AccuracyLevel accuracy) {
        return switch (accuracy) {
            case EXACT -> 0xFF235A23;
            case CONFIG_DERIVED -> 0xFF1F3A66;
            case USER_DEFINED -> 0xFF1E5555;
            case ESTIMATED -> 0xFF6A4E10;
            case UNKNOWN -> BADGE_WARN_BG;
        };
    }

    public static int accuracyBadgeFg(AccuracyLevel accuracy) {
        return switch (accuracy) {
            case EXACT -> 0xFFA8F0A8;
            case CONFIG_DERIVED -> BADGE_UG_TEXT;
            case USER_DEFINED -> 0xFF9CE8E8;
            case ESTIMATED -> BADGE_TEXT;
            case UNKNOWN -> BADGE_WARN_TEXT;
        };
    }

    public static int withAlpha(int argb, int alphaByte) {
        return ((alphaByte & 0xFF) << 24) | (argb & 0x00FFFFFF);
    }

    public static int darken(int argb, float factor) {
        int a = (argb >>> 24) & 0xFF;
        int r = Math.max(0, Math.min(255, Math.round(((argb >> 16) & 0xFF) * factor)));
        int g = Math.max(0, Math.min(255, Math.round(((argb >> 8) & 0xFF) * factor)));
        int b = Math.max(0, Math.min(255, Math.round((argb & 0xFF) * factor)));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /**
     * Appends {@code text} to tooltip {@code out}, split into lines no wider than {@code maxWidth}
     * (tooltips do not wrap on their own), every line styled with {@code style}.
     */
    public static void addWrapped(Font font, List<Component> out, String text, int maxWidth,
                                  ChatFormatting style) {
        for (FormattedText line : font.getSplitter().splitLines(text, Math.max(40, maxWidth), Style.EMPTY)) {
            out.add(Component.literal(line.getString()).withStyle(style));
        }
    }

    public static String fit(Font font, String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "\u2026";
        int contentWidth = Math.max(0, maxWidth - font.width(ellipsis));
        return font.plainSubstrByWidth(text, contentWidth) + ellipsis;
    }
}
