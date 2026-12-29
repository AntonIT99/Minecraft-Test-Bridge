package dev.testbridge.internal;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;

import net.minecraft.client.InputType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.testbridge.api.ArrayBuilder;
import dev.testbridge.api.StateBuilder;

/**
 * Reads and works the open screen, whichever mod it belongs to. Everything here runs on the client
 * thread.
 *
 * <p>
 * What was seen carries a snapshot number, and an input names the one it is based on. A screen that
 * changed in between has another number, so a click never lands on whatever took the button's place.
 */
final class ClientUi
{
    private static final int DRAG_STEPS = 8;

    private final Minecraft minecraft = Minecraft.getInstance();
    private final Map<String, AbstractWidget> widgets = new LinkedHashMap<>();
    private Screen seenScreen;
    private List<AbstractWidget> seenWidgets = List.of();
    private String seen = "";
    private long snapshot;

    /** Writes what is on screen, with the number of its snapshot. */
    void write(StateBuilder state)
    {
        look();
        state.put("snapshot", snapshot);
        describe(state);
    }

    private void look()
    {
        widgets.clear();
        String now = JsonWriter.document(this::describe);
        List<AbstractWidget> current = new ArrayList<>(widgets.values());
        if (minecraft.screen != seenScreen || !now.equals(seen) || !current.equals(seenWidgets))
        {
            snapshot++;
            seenScreen = minecraft.screen;
            seen = now;
            seenWidgets = current;
        }
    }

    private void describe(StateBuilder state)
    {
        Screen screen = minecraft.screen;
        state.put("screen", screenName(screen));
        state.put("screen_class", screen == null ? null : screen.getClass().getName());
        state.put("title", screen == null ? null : screen.getTitle().getString());
        state.put("in_world", minecraft.level != null && minecraft.player != null);
        // Every coordinate is in these units; a picture's pixels divided by gui_scale give them.
        state.put("gui_width", minecraft.getWindow().getGuiScaledWidth());
        state.put("gui_height", minecraft.getWindow().getGuiScaledHeight());
        state.put("gui_scale", minecraft.getWindow().getGuiScale());
        state.array("widgets", list ->
        {
            if (screen != null)
                visit(screen, "", list, Collections.newSetFromMap(new IdentityHashMap<>()));
        });
    }

    /** The class without its package, or {@code null} for no screen. */
    static String screenName(Screen screen)
    {
        if (screen == null)
            return null;
        String name = screen.getClass().getName();
        return name.substring(name.lastIndexOf('.') + 1);
    }

    private void visit(ContainerEventHandler parent, String path, ArrayBuilder list, Set<GuiEventListener> visited)
    {
        int index = 0;
        for (GuiEventListener child : parent.children())
        {
            String id = path + index++;
            if (!visited.add(child))
                continue;
            if (child instanceof AbstractWidget widget)
            {
                widgets.put(id, widget);
                list.object(entry -> describe(widget, id, entry));
            }
            if (child instanceof ContainerEventHandler container)
                visit(container, id + "/", list, visited);
        }
    }

    private static void describe(AbstractWidget widget, String id, StateBuilder entry)
    {
        entry.put("id", id);
        entry.put("type", widget.getClass().getSimpleName());
        entry.put("label", widget.getMessage().getString());
        if (widget.getMessage().getContents() instanceof TranslatableContents translation)
            entry.put("translation_key", translation.getKey());
        entry.put("x", widget.getX());
        entry.put("y", widget.getY());
        entry.put("width", widget.getWidth());
        entry.put("height", widget.getHeight());
        entry.put("active", widget.active);
        entry.put("visible", widget.visible);
        if (widget instanceof EditBox edit)
            entry.put("value", edit.getValue());
    }

    /**
     * @return the open screen
     * @throws BridgeException
     *             when there is none, or it is no longer as it was seen
     */
    private Screen screenOf(long expected)
    {
        look();
        if (expected != snapshot)
            throw new BridgeException(409, "The screen has changed since snapshot " + expected + "; read it again with ui_state");
        if (minecraft.screen == null)
            throw new BridgeException(409, "No screen is open");
        return minecraft.screen;
    }

    private AbstractWidget widget(String id)
    {
        AbstractWidget widget = widgets.get(id);
        if (widget == null || !widget.visible)
            throw new BridgeException(409, "No visible widget has the id " + id);
        return widget;
    }

    /** The middle of a widget that can be clicked. */
    double[] middleOf(long expected, String id)
    {
        screenOf(expected);
        AbstractWidget widget = widget(id);
        if (!widget.active)
            throw new BridgeException(409, "The widget " + id + " is disabled");
        return new double[]{widget.getX() + widget.getWidth() * 0.5D, widget.getY() + widget.getHeight() * 0.5D};
    }

    /**
     * Clicks a position, or drags from it.
     *
     * @param to
     *            where to let go, or {@code null} for the same place
     * @return whether the screen took the click
     */
    boolean click(long expected, double[] from, double[] to, int button, boolean shift)
    {
        Screen screen = screenOf(expected);
        requireInside(screen, from);
        if (to != null)
            requireInside(screen, to);
        if (shift)
            ClientInput.shift(true);
        try
        {
            // Some controls only take a click after a frame has marked them as hovered.
            GuiGraphics graphics = new GuiGraphics(minecraft, minecraft.renderBuffers().bufferSource());
            screen.render(graphics, (int) from[0], (int) from[1], 0F);
            graphics.flush();

            boolean handled = screen.mouseClicked(from[0], from[1], button);
            double[] end = to == null ? from : to;
            if (to != null)
                drag(screen, from, to, button);
            // The click may have opened another screen, which must not get the release.
            if (minecraft.screen == screen)
                screen.mouseReleased(end[0], end[1], button);
            return handled;
        }
        finally
        {
            if (shift)
                ClientInput.shift(false);
        }
    }

    private void drag(Screen screen, double[] from, double[] to, int button)
    {
        double stepX = (to[0] - from[0]) / DRAG_STEPS;
        double stepY = (to[1] - from[1]) / DRAG_STEPS;
        for (int step = 1; step <= DRAG_STEPS && minecraft.screen == screen; step++)
            screen.mouseDragged(from[0] + stepX * step, from[1] + stepY * step, button, stepX, stepY);
    }

    boolean scroll(long expected, double[] at, double notches)
    {
        Screen screen = screenOf(expected);
        requireInside(screen, at);
        return GameVersion.scroll(screen, at[0], at[1], notches);
    }

    private static void requireInside(Screen screen, double[] position)
    {
        if (position[0] < 0 || position[1] < 0 || position[0] >= screen.width || position[1] >= screen.height)
            throw new BridgeException(400, "The position is outside the screen, which is " + screen.width + " x " + screen.height + " in GUI units");
    }

    /** Rests the pointer at a position, so that the next frames show the tooltip there. */
    void hover(long expected, double[] at)
    {
        requireInside(screenOf(expected), at);
        double scale = minecraft.getWindow().getGuiScale();
        ClientInput.movePointer((int) (at[0] * scale), (int) (at[1] * scale));
    }

    /** Focuses a widget as the Tab key does, which shows its tooltip without a pointer. */
    void focus(long expected, String id)
    {
        Screen screen = screenOf(expected);
        AbstractWidget widget = widget(id);
        minecraft.setLastInputType(InputType.KEYBOARD_TAB);
        screen.setFocused(widget);
    }

    /**
     * Types into the focused field.
     *
     * @return how many characters the screen took
     */
    long type(String text, boolean replace)
    {
        Screen screen = minecraft.screen;
        if (screen == null)
            throw new BridgeException(409, "No screen is open");
        if (replace)
        {
            EditBox edit = focusedField(screen);
            if (edit == null)
                throw new BridgeException(409, "No text field has the focus. Click one first. If the screen draws its own fields, empty them with press_key end and then backspace, with times.");
            edit.setValue("");
        }
        long taken = 0;
        // Typing can close the screen, and the next one must not get the rest.
        for (int index = 0; index < text.length() && minecraft.screen == screen; index++)
            if (screen.charTyped(text.charAt(index), 0))
                taken++;
        return taken;
    }

    private EditBox focusedField(Screen screen)
    {
        if (focused(screen) instanceof EditBox edit)
            return edit;
        // The creative inventory passes everything typed to its search field without giving it the screen's focus.
        look();
        return widgets.values().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).filter(edit -> edit.visible && edit.isFocused()).findFirst().orElse(null);
    }

    private static GuiEventListener focused(ContainerEventHandler container)
    {
        GuiEventListener focused = container.getFocused();
        return focused instanceof ContainerEventHandler inner && inner.getFocused() != null ? focused(inner) : focused;
    }

    /** Closes the screen as its own Escape key does, so that it can save. */
    void close(long expected)
    {
        Screen screen = screenOf(expected);
        screen.onClose();
        // Some screens leave by grabbing the mouse, which does nothing while the window is in the background.
        if (minecraft.screen == screen && !minecraft.isWindowActive())
            minecraft.setScreen(null);
    }

    /**
     * @param shift
     *            whether to draw the screen as it looks while Shift is held, for tooltips that say more then
     */
    NativeImage capture(boolean shift)
    {
        if (shift)
            drawWithShift();
        return Screenshot.takeScreenshot(minecraft.getMainRenderTarget());
    }

    /** Draws the screen once more, over the current frame. */
    private void drawWithShift()
    {
        Screen screen = minecraft.screen;
        if (screen == null)
            throw new BridgeException(409, "No screen is open");
        double scale = minecraft.getWindow().getGuiScale();
        minecraft.getMainRenderTarget().bindWrite(true);
        // The game takes its GUI depth range down after each frame, and without it everything drawn here would be clipped.
        RenderSystem.backupProjectionMatrix();
        RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0F, (float) (minecraft.getWindow().getWidth() / scale), (float) (minecraft.getWindow().getHeight() / scale), 0F, 1000F, 21000F),
            VertexSorting.ORTHOGRAPHIC_Z);
        RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
        ClientInput.shift(true);
        try
        {
            GuiGraphics graphics = new GuiGraphics(minecraft, minecraft.renderBuffers().bufferSource());
            graphics.pose().translate(0F, 0F, -10500F);
            screen.renderWithTooltip(graphics, (int) (minecraft.mouseHandler.xpos() / scale), (int) (minecraft.mouseHandler.ypos() / scale), 0F);
            graphics.flush();
        }
        finally
        {
            ClientInput.shift(false);
            RenderSystem.restoreProjectionMatrix();
        }
    }
}
