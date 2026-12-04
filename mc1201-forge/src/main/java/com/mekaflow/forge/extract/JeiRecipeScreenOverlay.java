package com.mekaflow.forge.extract;

import com.mekaflow.core.graph.ChartDirection;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.forge.MekaFlowClientForge;
import com.mekaflow.forge.ModIntegrations;
import com.mekaflow.forge.client.ui.ChartSessionState;
import com.mekaflow.forge.client.ui.VanillaGuiStyle;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.handlers.IGuiProperties;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.api.runtime.IRecipesGui;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Adds quick-open MekaFlow chart buttons styled with vanilla Minecraft stone panels directly to
 * JEI's recipe viewer screen.
 *
 * <p>Loaded lazily only when {@link ModIntegrations#JEI} is present so JEI API types never enter
 * the class-loading graph when JEI is not installed.</p>
 */
public final class JeiRecipeScreenOverlay {

    // §5.3: 20px buttons in a 28px strip, each with a 12px icon area on the left.
    private static final int BUTTON_HEIGHT = 20;
    private static final int ICON_AREA = 12;
    private static final int BUTTON_GAP = 2;
    private static final int STRIP_PAD = 4;

    private static final Map<String, Optional<Field>> FIELD_CACHE = new HashMap<>(8);
    private static final Map<Class<?>, Optional<Method>> METHOD_CACHE = new HashMap<>(4);

    private static boolean registered;

    private JeiRecipeScreenOverlay() {
    }

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        MinecraftForge.EVENT_BUS.addListener(JeiRecipeScreenOverlay::onScreenRenderPost);
        MinecraftForge.EVENT_BUS.addListener(JeiRecipeScreenOverlay::onMouseButtonPressedPre);
    }

    private static void onScreenRenderPost(ScreenEvent.Render.Post event) {
        Screen screen = event.getScreen();
        if (!(screen instanceof IRecipesGui)) {
            return;
        }
        IJeiRuntime runtime = JeiPluginBridge.getRuntime();
        if (runtime == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        Font font = minecraft.font;
        Optional<ResourceKey> focused = JeiHoverAdapter.focusedInRecipesGui(screen);
        List<ActionButton> buttons = layoutButtons(screen, runtime, font);
        if (buttons.isEmpty()) {
            return;
        }
        int mouseX = event.getMouseX();
        int mouseY = event.getMouseY();
        GuiGraphics graphics = event.getGuiGraphics();
        boolean enabled = focused.isPresent();

        int stripLeft = buttons.get(0).x - STRIP_PAD;
        ActionButton last = buttons.get(buttons.size() - 1);
        int stripRight = last.x + last.width + STRIP_PAD;
        int stripTop = buttons.get(0).y - STRIP_PAD;
        int stripHeight = BUTTON_HEIGHT + STRIP_PAD * 2;

        ActionButton hovered = null;
        // The direction of the chart session the JEI screen was opened over is drawn selected.
        ChartDirection current = ChartSessionState.getInstance().direction();
        graphics.pose().pushPose();
        graphics.pose().translate(0.0f, 0.0f, 200.0f);
        VanillaGuiStyle.drawPanel(graphics, stripLeft, stripTop, stripRight - stripLeft, stripHeight);
        for (ActionButton button : buttons) {
            boolean isHovered = button.contains(mouseX, mouseY);
            if (isHovered) {
                hovered = button;
            }
            VanillaGuiStyle.ButtonState state = !enabled
                    ? VanillaGuiStyle.ButtonState.DISABLED
                    : (isHovered ? VanillaGuiStyle.ButtonState.HOVER
                    : (button.direction == current ? VanillaGuiStyle.ButtonState.ACTIVE
                    : VanillaGuiStyle.ButtonState.NORMAL));
            drawButton(graphics, font, button, state);
        }
        graphics.pose().popPose();

        if (hovered != null) {
            List<Component> tooltip = new ArrayList<>(2);
            tooltip.add(Component.translatable("screen.mekaflow.jei.tooltip.open")
                    .withStyle(ChatFormatting.AQUA));
            if (focused.isPresent()) {
                tooltip.add(Component.translatable("screen.mekaflow.jei.tooltip.target",
                        focused.get().displayName()).withStyle(ChatFormatting.GRAY));
            } else {
                tooltip.add(Component.translatable("screen.mekaflow.jei.tooltip.no_focus")
                        .withStyle(ChatFormatting.GRAY));
            }
            graphics.renderComponentTooltip(font, tooltip, mouseX, mouseY);
        }
    }

    private static void drawButton(GuiGraphics graphics, Font font, ActionButton button,
                                   VanillaGuiStyle.ButtonState state) {
        VanillaGuiStyle.drawBevelButtonBg(graphics, button.x, button.y, button.width, button.height, state);
        int textColor = switch (state) {
            case HOVER, ACTIVE -> VanillaGuiStyle.TEXT_BTN_HOVER;
            case DISABLED -> VanillaGuiStyle.TEXT_DISABLED;
            default -> VanillaGuiStyle.TEXT_BTN;
        };
        int textY = button.y + (button.height - font.lineHeight) / 2 + 1;
        String icon = directionGlyph(button.direction);
        graphics.drawString(font, icon, button.x + 3 + (ICON_AREA - font.width(icon)) / 2, textY, textColor, true);
        int labelLeft = button.x + 3 + ICON_AREA;
        int labelW = Math.max(4, button.x + button.width - 3 - labelLeft);
        String label = VanillaGuiStyle.fit(font, button.label.getString(), labelW);
        graphics.drawString(font, label, labelLeft + (labelW - font.width(label)) / 2, textY, textColor, true);
    }

    private static String directionGlyph(ChartDirection direction) {
        return switch (direction) {
            case UPSTREAM -> "←";
            case DOWNSTREAM -> "→";
            case BIDIRECTIONAL -> "↔";
        };
    }

    private static void onMouseButtonPressedPre(ScreenEvent.MouseButtonPressed.Pre event) {
        if (event.getButton() != 0) {
            return;
        }
        Screen screen = event.getScreen();
        if (!(screen instanceof IRecipesGui)) {
            return;
        }
        IJeiRuntime runtime = JeiPluginBridge.getRuntime();
        if (runtime == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        List<ActionButton> buttons = layoutButtons(screen, runtime, minecraft.font);
        double mouseX = event.getMouseX();
        double mouseY = event.getMouseY();
        for (ActionButton button : buttons) {
            if (!button.contains(mouseX, mouseY)) {
                continue;
            }
            Optional<ResourceKey> focused = JeiHoverAdapter.focusedInRecipesGui(screen);
            if (focused.isPresent()) {
                minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
                MekaFlowClientForge.openChart(focused.get(), button.direction, screen);
            }
            event.setCanceled(true);
            return;
        }
    }

    private static List<ActionButton> layoutButtons(Screen screen, IJeiRuntime runtime, Font font) {
        int guiLeft;
        int guiTop;
        int guiWidth;
        int guiHeight;
        Optional<IGuiProperties> properties = runtime.getScreenHelper().getGuiProperties(screen);
        if (properties.isPresent()) {
            IGuiProperties p = properties.get();
            guiLeft = p.getGuiLeft();
            guiTop = p.getGuiTop();
            guiWidth = p.getGuiXSize();
            guiHeight = p.getGuiYSize();
        } else {
            guiWidth = Math.min(176, Math.max(120, screen.width - 16));
            guiHeight = Math.min(166, Math.max(100, screen.height - 40));
            guiLeft = (screen.width - guiWidth) / 2;
            guiTop = Math.max(16, (screen.height - guiHeight) / 2);
        }

        Component upLabel = Component.translatable("screen.mekaflow.jei.button.upstream");
        Component downLabel = Component.translatable("screen.mekaflow.jei.button.downstream");
        Component bothLabel = Component.translatable("screen.mekaflow.jei.button.bidirectional");

        int[] widths = {
                Math.max(46, font.width(upLabel) + 12) + ICON_AREA,
                Math.max(28, font.width(downLabel) + 12) + ICON_AREA,
                Math.max(32, font.width(bothLabel) + 12) + ICON_AREA
        };
        int maxBarWidth = Math.max(96, Math.min(screen.width - 16, Math.max(guiWidth - 8, 152)));
        int totalGap = BUTTON_GAP * 2;
        int sum = widths[0] + widths[1] + widths[2];
        if (sum + totalGap > maxBarWidth) {
            double scale = (double) (maxBarWidth - totalGap) / Math.max(1, sum);
            for (int i = 0; i < widths.length; i++) {
                widths[i] = Math.max(24, (int) Math.floor(widths[i] * scale));
            }
            sum = widths[0] + widths[1] + widths[2];
        }

        int barWidth = sum + totalGap;
        // Center on the recipe itself: the GUI area also spans JEI's catalyst column on the left,
        // so its center sits visibly left of the recipe.
        RecipeBounds recipeBounds = findRecipeBounds(screen);
        int centerX = recipeBounds != null
                ? (recipeBounds.left() + recipeBounds.right()) / 2
                : guiLeft + guiWidth / 2;
        int startX = centerX - barWidth / 2;
        startX = Math.max(8, Math.min(startX, Math.max(8, screen.width - barWidth - 8)));

        int guiBottom = guiTop + guiHeight;
        int maxRecipeBottom = recipeBounds != null ? recipeBounds.bottom() : -1;
        int stripH = BUTTON_HEIGHT + STRIP_PAD * 2;
        int barY;
        if (maxRecipeBottom > guiTop && maxRecipeBottom + 6 + stripH <= guiBottom - 4) {
            int freeSpace = (guiBottom - 4) - (maxRecipeBottom + 6);
            int offset = Math.min(8, Math.max(0, (freeSpace - stripH) / 3));
            barY = maxRecipeBottom + 6 + offset + STRIP_PAD;
        } else if (guiBottom + 3 + stripH <= screen.height - 2) {
            barY = guiBottom + 3 + STRIP_PAD;
        } else {
            barY = Math.max(6, Math.min(guiBottom - BUTTON_HEIGHT - 8, screen.height - BUTTON_HEIGHT - 8));
        }

        List<ActionButton> buttons = new ArrayList<>(3);
        int x = startX;
        buttons.add(new ActionButton(x, barY, widths[0], BUTTON_HEIGHT, upLabel, ChartDirection.UPSTREAM));
        x += widths[0] + BUTTON_GAP;
        buttons.add(new ActionButton(x, barY, widths[1], BUTTON_HEIGHT, downLabel, ChartDirection.DOWNSTREAM));
        x += widths[1] + BUTTON_GAP;
        buttons.add(new ActionButton(x, barY, widths[2], BUTTON_HEIGHT, bothLabel, ChartDirection.BIDIRECTIONAL));
        return buttons;
    }

    /** Horizontal extent and lowest edge of the recipe layouts on the current page. */
    private record RecipeBounds(int left, int right, int bottom) {
    }

    @Nullable
    private static RecipeBounds findRecipeBounds(Screen screen) {
        try {
            Object layouts = readField(screen, "layouts");
            if (layouts == null) {
                return null;
            }
            Object listObj = readField(layouts, "recipeLayoutsWithButtons");
            if (!(listObj instanceof Collection<?> entries) || entries.isEmpty()) {
                return null;
            }
            int minLeft = Integer.MAX_VALUE;
            int maxRight = Integer.MIN_VALUE;
            int maxBottom = -1;
            for (Object entry : entries) {
                if (entry == null) {
                    continue;
                }
                IRecipeLayoutDrawable<?> drawable = extractDrawable(entry);
                if (drawable == null) {
                    continue;
                }
                Rect2i rect = drawable.getRectWithBorder();
                if (rect == null || rect.getHeight() <= 0) {
                    rect = drawable.getRect();
                }
                if (rect != null && rect.getHeight() > 0 && rect.getWidth() > 0) {
                    minLeft = Math.min(minLeft, rect.getX());
                    maxRight = Math.max(maxRight, rect.getX() + rect.getWidth());
                    maxBottom = Math.max(maxBottom, rect.getY() + rect.getHeight());
                }
            }
            return maxBottom < 0 ? null : new RecipeBounds(minLeft, maxRight, maxBottom);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    @Nullable
    private static IRecipeLayoutDrawable<?> extractDrawable(Object entry) throws ReflectiveOperationException {
        if (entry instanceof IRecipeLayoutDrawable<?> drawable) {
            return drawable;
        }
        Optional<Method> methodOpt = METHOD_CACHE.computeIfAbsent(entry.getClass(), cls -> {
            try {
                Method m = cls.getMethod("recipeLayout");
                m.setAccessible(true);
                return Optional.of(m);
            } catch (NoSuchMethodException ignored) {
                return Optional.empty();
            }
        });
        if (methodOpt.isPresent()) {
            Object result = methodOpt.get().invoke(entry);
            if (result instanceof IRecipeLayoutDrawable<?> drawable) {
                return drawable;
            }
        }
        Object field = readField(entry, "recipeLayout");
        return field instanceof IRecipeLayoutDrawable<?> drawable ? drawable : null;
    }

    @Nullable
    private static Object readField(Object target, String name) throws ReflectiveOperationException {
        String key = target.getClass().getName() + "#" + name;
        Optional<Field> fieldOpt = FIELD_CACHE.computeIfAbsent(key, k -> {
            Class<?> type = target.getClass();
            while (type != null) {
                try {
                    Field f = type.getDeclaredField(name);
                    f.setAccessible(true);
                    return Optional.of(f);
                } catch (NoSuchFieldException ignored) {
                    type = type.getSuperclass();
                }
            }
            return Optional.empty();
        });
        return fieldOpt.isPresent() ? fieldOpt.get().get(target) : null;
    }

    private record ActionButton(int x, int y, int width, int height,
                                Component label, ChartDirection direction) {
        private boolean contains(double mouseX, double mouseY) {
            return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
        }
    }
}
