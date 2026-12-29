package dev.testbridge.internal;

import com.mojang.blaze3d.platform.InputConstants;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeWin32;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

import java.util.Arrays;

/**
 * Keys, mouse buttons and the pointer, for this client only: the desktop's own pointer and focus stay
 * with whoever sits there. Everything here runs on the client thread.
 *
 * <p>
 * Where the game reads a key or button from GLFW rather than from an event, only a window message
 * reaches it. The client sends those to its own window, so they also work in the background and on
 * another computer. That part needs Windows.
 */
final class ClientInput
{
    /** What {@code Entity.turn} makes of one step of the mouse. */
    private static final double DEGREES_PER_MOUSE_STEP = 0.15D;

    private static final int WM_KEYDOWN = 0x100;
    private static final int WM_KEYUP = 0x101;
    private static final int WM_MOUSEMOVE = 0x200;
    private static final int WM_LBUTTONDOWN = 0x201;
    private static final int WM_LBUTTONUP = 0x202;
    private static final int WM_RBUTTONDOWN = 0x204;
    private static final int WM_RBUTTONUP = 0x205;
    private static final int VK_SHIFT = 0x10;
    /** Scan code of the left Shift key and a repeat count of one; for a release also "was down" and "goes up". */
    private static final long SHIFT_DOWN_DETAILS = 0x2A0001L;
    private static final long SHIFT_UP_DETAILS = 0xC02A0001L;

    private ClientInput()
    {}

    /** Presses or releases a mouse button in the middle of the window, where the crosshair is. */
    static void mouseButton(boolean left, boolean down)
    {
        var window = Minecraft.getInstance().getWindow();
        int message = left ? down ? WM_LBUTTONDOWN : WM_LBUTTONUP : down ? WM_RBUTTONDOWN : WM_RBUTTONUP;
        int held = down ? left ? 1 : 2 : 0;
        // Posted, not sent: the game handles it with the rest of the next frame's input, as a real one.
        User32.INSTANCE.PostMessage(window(), message, new WinDef.WPARAM(held), position(window.getScreenWidth() / 2, window.getScreenHeight() / 2));
    }

    /**
     * Presses or releases the left Shift key. Screens ask GLFW whether it is down, so the message is
     * handled at once, before the next input or frame. GLFW releases it by itself at the end of the
     * frame while the window has the focus.
     */
    static void shift(boolean down)
    {
        User32.INSTANCE.SendMessage(window(), down ? WM_KEYDOWN : WM_KEYUP, new WinDef.WPARAM(VK_SHIFT), new WinDef.LPARAM(down ? SHIFT_DOWN_DETAILS : SHIFT_UP_DETAILS));
    }

    /** Moves the pointer the game sees, in window pixels. */
    static void movePointer(int x, int y)
    {
        User32.INSTANCE.SendMessage(window(), WM_MOUSEMOVE, new WinDef.WPARAM(0), position(x, y));
    }

    private static WinDef.LPARAM position(int x, int y)
    {
        return new WinDef.LPARAM((long) y << 16 | x);
    }

    private static WinDef.HWND window()
    {
        if (!Platform.isWindows())
            throw new BridgeException(409, "This input is a window message, which only works on Windows");
        return new WinDef.HWND(new Pointer(GLFWNativeWin32.glfwGetWin32Window(Minecraft.getInstance().getWindow().getWindow())));
    }

    /** Presses and releases a key, handled by whatever would handle the real one: the open screen, or the key bindings. */
    static void pressKey(String name)
    {
        Minecraft minecraft = Minecraft.getInstance();
        int key = keyCode(name);
        int scanCode = GLFW.glfwGetKeyScancode(key);
        long window = minecraft.getWindow().getWindow();
        minecraft.keyboardHandler.keyPress(window, key, scanCode, GLFW.GLFW_PRESS, 0);
        minecraft.keyboardHandler.keyPress(window, key, scanCode, GLFW.GLFW_RELEASE, 0);
    }

    static int keyCode(String name)
    {
        try
        {
            return InputConstants.getKey("key.keyboard." + name).getValue();
        }
        catch (IllegalArgumentException unknown)
        {
            throw new BridgeException(400, "No key is called " + name + "; examples are e, 1, escape, enter, backspace, tab, space, f5, left.shift and page.up");
        }
    }

    /**
     * Holds or releases a key binding. Holding it counts as a press too, which is what bindings such
     * as {@code key.attack} act on.
     */
    static void holdKey(String name, boolean down)
    {
        KeyMapping binding = Arrays.stream(Minecraft.getInstance().options.keyMappings).filter(mapping -> mapping.getName().equals(name)).findFirst()
            .orElseThrow(() -> new BridgeException(400, "No key binding is called " + name + "; examples are key.forward, key.sneak and key.attack"));
        binding.setDown(down);
        if (down)
            KeyMapping.click(InputConstants.getKey(binding.saveString()));
    }

    /** Turns the view by degrees, the way the mouse does. */
    static LocalPlayer turn(double yaw, double pitch)
    {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null)
            throw new BridgeException(409, "No player; load a world first");
        player.turn(yaw / DEGREES_PER_MOUSE_STEP, pitch / DEGREES_PER_MOUSE_STEP);
        return player;
    }
}
