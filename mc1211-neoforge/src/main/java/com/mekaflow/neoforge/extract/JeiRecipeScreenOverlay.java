package com.mekaflow.neoforge.extract;

import com.mekaflow.core.graph.ChartDirection;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.neoforge.MekaFlowClientNeoForge;
import com.mekaflow.neoforge.ModIntegrations;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.buttons.IButtonState;
import mezz.jei.api.gui.buttons.IIconButtonController;
import mezz.jei.api.gui.builder.ITooltipBuilder;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.gui.inputs.IJeiUserInput;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.advanced.IRecipeButtonControllerFactory;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.api.runtime.IRecipesGui;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Adds a book button to JEI's side-button column of each recipe that opens the MekaFlow chart of
 * that recipe's output. Left and right click both open the upstream chart.
 *
 * <p>JEI lays the button out with its own transfer and bookmark buttons, so visible buttons stay
 * packed. JEI only forwards left clicks to recipe buttons; right clicks are taken from the screen
 * event against the areas drawn in the last frame.</p>
 *
 * <p>Loaded lazily only when {@link ModIntegrations#JEI} is present so JEI API types never enter
 * the class-loading graph when JEI is not installed.</p>
 */
public final class JeiRecipeScreenOverlay {

    private static final int ICON_SIZE = 11;
    private static ItemStack bookIconStack;
    private static final IDrawable BOOK_ICON = new IDrawable() {
        @Override
        public int getWidth() {
            return ICON_SIZE;
        }

        @Override
        public int getHeight() {
            return ICON_SIZE;
        }

        @Override
        public void draw(GuiGraphics graphics, int xOffset, int yOffset) {
            if (bookIconStack == null) {
                bookIconStack = new ItemStack(Items.BOOK);
            }
            float scale = ICON_SIZE / 16.0f;
            graphics.pose().pushPose();
            graphics.pose().translate(xOffset, yOffset, 0.0f);
            graphics.pose().scale(scale, scale, 1.0f);
            graphics.renderItem(bookIconStack, 0, 0);
            graphics.pose().popPose();
        }
    };

    /** Buttons drawn in the current frame of the recipe screen, for right-click hit tests. */
    private static final List<DrawnButton> DRAWN = new ArrayList<>();

    private static volatile boolean registered;

    private JeiRecipeScreenOverlay() {
    }

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        NeoForge.EVENT_BUS.addListener(JeiRecipeScreenOverlay::onScreenRenderPre);
        NeoForge.EVENT_BUS.addListener(JeiRecipeScreenOverlay::onMouseButtonPressedPre);
    }

    public static IRecipeButtonControllerFactory buttonFactory() {
        return new IRecipeButtonControllerFactory() {
            @Override
            public <T> IIconButtonController createButtonController(IRecipeLayoutDrawable<T> layout) {
                return new ChartButtonController(layout);
            }
        };
    }

    private static void onScreenRenderPre(ScreenEvent.Render.Pre event) {
        if (event.getScreen() instanceof IRecipesGui) {
            DRAWN.clear();
        }
    }

    private static void onMouseButtonPressedPre(ScreenEvent.MouseButtonPressed.Pre event) {
        if (event.getButton() != 1 || !(event.getScreen() instanceof IRecipesGui)) {
            return;
        }
        for (DrawnButton drawn : DRAWN) {
            if (drawn.contains(event.getMouseX(), event.getMouseY())) {
                Minecraft.getInstance().getSoundManager()
                        .play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
                drawn.controller.open();
                event.setCanceled(true);
                return;
            }
        }
    }

    private static final class ChartButtonController implements IIconButtonController {

        private final IRecipeLayoutDrawable<?> layout;

        private ChartButtonController(IRecipeLayoutDrawable<?> layout) {
            this.layout = layout;
        }

        @Override
        public void initState(IButtonState state) {
            state.setIcon(BOOK_ICON);
            state.setVisible(!layout.getRecipeSlotsView().getSlotViews(RecipeIngredientRole.OUTPUT).isEmpty());
        }

        @Override
        public boolean onPress(IJeiUserInput input) {
            if (!input.isSimulate()) {
                open();
            }
            return true;
        }

        @Override
        public void getTooltips(ITooltipBuilder tooltip) {
            Optional<ResourceKey> target = target();
            if (target.isEmpty()) {
                return;
            }
            tooltip.add(Component.translatable("screen.mekaflow.jei.tooltip.open")
                    .withStyle(ChatFormatting.AQUA));
            tooltip.add(Component.translatable("screen.mekaflow.jei.tooltip.target",
                    target.get().displayName()).withStyle(ChatFormatting.GRAY));
        }

        @Override
        public void drawExtras(GuiGraphics graphics, Rect2i area, int mouseX, int mouseY, float partialTicks) {
            DRAWN.add(new DrawnButton(area, this));
        }

        private void open() {
            Screen screen = Minecraft.getInstance().screen;
            target().ifPresent(key -> MekaFlowClientNeoForge.openChart(key, ChartDirection.UPSTREAM, screen));
        }

        /** The focused ingredient when it is one of the recipe's outputs, else the first displayed output. */
        private Optional<ResourceKey> target() {
            IJeiRuntime runtime = JeiPluginBridge.getRuntime();
            if (runtime == null) {
                return Optional.empty();
            }
            List<IRecipeSlotView> outputs = layout.getRecipeSlotsView().getSlotViews(RecipeIngredientRole.OUTPUT);
            Optional<ResourceKey> focused = JeiHoverAdapter.focusedInRecipesGui(Minecraft.getInstance().screen);
            if (focused.isPresent()) {
                ResourceKey focus = focused.get();
                for (IRecipeSlotView slot : outputs) {
                    boolean match = slot.getAllIngredients()
                            .anyMatch(typed -> JeiHoverAdapter.fromTypedIngredient(typed, runtime)
                                    .filter(focus::equals).isPresent());
                    if (match) {
                        return focused;
                    }
                }
            }
            for (IRecipeSlotView slot : outputs) {
                Optional<ResourceKey> key = slot.getDisplayedIngredient()
                        .flatMap(typed -> JeiHoverAdapter.fromTypedIngredient(typed, runtime));
                if (key.isPresent()) {
                    return key;
                }
            }
            return Optional.empty();
        }
    }

    private record DrawnButton(Rect2i area, ChartButtonController controller) {
        private boolean contains(double mouseX, double mouseY) {
            return mouseX >= area.getX() && mouseX < area.getX() + area.getWidth()
                    && mouseY >= area.getY() && mouseY < area.getY() + area.getHeight();
        }
    }
}
