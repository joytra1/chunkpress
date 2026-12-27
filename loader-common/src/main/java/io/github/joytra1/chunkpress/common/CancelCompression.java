package io.github.joytra1.chunkpress.common;

import java.nio.FloatBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import org.lwjgl.sdl.SDLMouse;
import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * "Cancel Compression" on the leave-world screen. Minecraft's disconnect loop discards most input events, so a normal
 * button press can be lost; this also watches the mouse state, which works whichever thread or mod reads the events.
 */
public final class CancelCompression {
    private static final Logger LOG = LoggerFactory.getLogger("ChunkPress");
    private static final int WIDTH = 200, HEIGHT = 20;
    private static volatile boolean requested;
    private static boolean armed, wasDown = true;

    private CancelCompression() {}

    public static boolean requested() { return requested; }

    public static void reset() { requested = false; }

    /** Created off-screen; {@link #update} moves it into view. */
    public static Button create() {
        return Button.builder(Component.literal("Cancel Compression"), b -> requested = true).bounds(-10000, -10000, WIDTH, HEIGHT).build();
    }

    private static java.lang.reflect.Field sdlField;
    private static java.lang.reflect.Method runTasks;

    /** Minecraft.disconnect's wait loop only renders, so deliver queued input to the current screen ourselves. */
    public static void pollInput() {
        try {
            if (sdlField == null) {
                sdlField = net.minecraft.client.Minecraft.class.getDeclaredField("sdlEventHandler");
                sdlField.setAccessible(true);
            }
            ((com.mojang.blaze3d.platform.SDLEventHandler) sdlField.get(net.minecraft.client.Minecraft.getInstance())).pollEvents();
            // SDLEventHandler only queues input via Minecraft.execute; run those tasks so the click is delivered
            if (runTasks == null) {
                runTasks = net.minecraft.util.thread.BlockableEventLoop.class.getDeclaredMethod("runAllTasks");
                runTasks.setAccessible(true);
            }
            runTasks.invoke(net.minecraft.client.Minecraft.getInstance());
        } catch (ReflectiveOperationException e) {
            LOG.warn("Cannot poll input on the leave-world screen", e);
        }
    }

    /** Call every frame on the render thread. */
    public static void update(Button button, int screenWidth, int screenHeight, boolean show) {
        int left = screenWidth / 2 - WIDTH / 2, top = screenHeight / 2 + 50;
        button.setPosition(show ? left : -10000, show ? top : -10000);
        button.active = !requested;
        if (!show) { armed = false; wasDown = true; return; }
        // Deliver queued clicks here, or some setups (Ixeris) replay them onto the title screen afterwards.
        pollInput();
        var window = Minecraft.getInstance().getWindow();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer mx = stack.mallocFloat(1), my = stack.mallocFloat(1);
            boolean down = (SDLMouse.SDL_GetMouseState(mx, my) & 1) != 0; // bit 0 = left button
            double x = MouseHandler.getScaledXPos(window, mx.get(0)), y = MouseHandler.getScaledYPos(window, my.get(0));
            boolean over = x >= left && x < left + WIDTH && y >= top && y < top + HEIGHT;
            if (down && !wasDown) armed = over;
            else if (!down) {
                if (armed && over) requested = true;
                armed = false;
            }
            wasDown = down;
        }
        if (requested) button.setMessage(Component.literal("Cancelling..."));
    }
}
