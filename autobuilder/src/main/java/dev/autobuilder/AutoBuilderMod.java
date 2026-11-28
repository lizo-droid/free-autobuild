package dev.autobuilder;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

public class AutoBuilderMod implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("autobuilder");

    private static Config config;
    private static AuctionBuyer buyer;
    private static Builder builder;
    private static KeyMapping openKey;

    public static Config config() { return config; }
    public static Builder builder() { return builder; }

    @Override
    public void onInitializeClient() {
        config = Config.load();
        buyer = new AuctionBuyer(config);
        builder = new Builder(config, buyer);

        // Right Shift opens the GUI (rebindable in Options > Controls)
        openKey = KeyBindingHelper.registerKeyBinding(
                new KeyMapping("key.autobuilder.open", InputConstants.KEY_RSHIFT, "key.categories.misc"));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (openKey.consumeClick()) {
                if (mc.screen == null && mc.player != null) mc.setScreen(new BuilderScreen());
            }
            builder.tick(mc);
        });
        HudRenderCallback.EVENT.register((g, delta) -> renderHud(g));
    }

    // ------------------------------------------------------------------ helpers used by the GUI

    public static Path schematicsDir() {
        return FabricLoader.getInstance().getGameDir().resolve(config.schematicsDir);
    }

    public static List<String> schematicNames() {
        List<String> out = new ArrayList<>();
        try {
            Files.createDirectories(schematicsDir());
            try (Stream<Path> s = Files.list(schematicsDir())) {
                s.map(p -> p.getFileName().toString())
                        .filter(n -> n.endsWith(".litematic") || n.endsWith(".schem"))
                        .sorted()
                        .forEach(out::add);
            }
        } catch (IOException ignored) { }
        return out;
    }

    // ------------------------------------------------------------------ HUD (shown while the GUI is closed)

    private static void renderHud(GuiGraphics g) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui || mc.player == null || mc.screen instanceof BuilderScreen) return;
        if (builder.state == Builder.State.IDLE && !builder.ready()) return;
        List<String> lines = new ArrayList<>();
        lines.add("§6Auto Builder §f" + (builder.schematic() == null ? "" : builder.schematic().name)
                + " §8(Right Shift = menu)");
        lines.add("§7State: §a" + builder.state + " §7- §f" + builder.status);
        lines.add("§7Placed: §f" + builder.placed() + "  §7Remaining: §f" + builder.remaining()
                + "  §7Skipped: §c" + builder.failed());
        lines.add("§7Action: §f" + builder.action);
        if (!builder.lastMessage.isEmpty()) lines.add("§7" + builder.lastMessage);
        int y = 4;
        for (String l : lines) {
            g.drawString(mc.font, l, 4, y, 0xFFFFFF, true);
            y += 10;
        }
    }
}
