package dev.autobuilder;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.Map;

/** The Auto Builder menu. Opens with Right Shift (press it again or Esc to close). */
public class BuilderScreen extends Screen {
    private static final int PER_PAGE = 5;
    private static int page = 0;
    private static String selected = null;
    private static String message = "";

    private Button buyButton;
    private EditBox priceBox;
    private Button originButton;

    public BuilderScreen() {
        super(Component.literal("Auto Builder"));
    }

    @Override
    public boolean isPauseScreen() {
        return false; // the game (and the builder) keep running
    }

    @Override
    protected void init() {
        Config cfg = AutoBuilderMod.config();
        Builder b = AutoBuilderMod.builder();
        int w = 260;
        int x = this.width / 2 - w / 2;
        int y = 28;

        // ---- schematic list ----
        List<String> names = AutoBuilderMod.schematicNames();
        int pages = Math.max(1, (names.size() + PER_PAGE - 1) / PER_PAGE);
        page = Math.min(page, pages - 1);
        for (int i = 0; i < PER_PAGE; i++) {
            int idx = page * PER_PAGE + i;
            if (idx >= names.size()) break;
            String n = names.get(idx);
            String label = (n.equals(selected) ? "§a> " : "") + n;
            addRenderableWidget(Button.builder(Component.literal(label), btn -> loadSchematic(n))
                    .bounds(x, y, w, 18).build());
            y += 20;
        }
        if (names.isEmpty()) y += 20;
        y = 28 + PER_PAGE * 20 + 2;
        addRenderableWidget(Button.builder(Component.literal("<"), btn -> {
            page = Math.max(0, page - 1);
            rebuildWidgets();
        }).bounds(x, y, 40, 18).build());
        addRenderableWidget(Button.builder(Component.literal(">"), btn -> {
            page = Math.min(pages - 1, page + 1);
            rebuildWidgets();
        }).bounds(x + w - 40, y, 40, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Refresh list"), btn -> rebuildWidgets())
                .bounds(x + 44, y, w - 88, 18).build());
        y += 24;

        // ---- origin ----
        originButton = addRenderableWidget(Button.builder(Component.literal(originLabel(b)), btn -> {
            if (minecraft.player != null) {
                BlockPos p = minecraft.player.blockPosition();
                b.setOrigin(p);
                message = "Origin set to " + p.toShortString();
                btn.setMessage(Component.literal(originLabel(b)));
            }
        }).bounds(x, y, w, 18).build());
        y += 22;

        // ---- run controls ----
        int bw = (w - 8) / 3;
        addRenderableWidget(Button.builder(Component.literal("§aStart / Resume"), btn -> {
            if (!b.ready()) {
                message = "Pick a schematic and set the origin first";
            } else {
                b.start();
                message = "Building " + b.total() + " blocks";
            }
        }).bounds(x, y, bw, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Pause"), btn -> b.pause("by you"))
                .bounds(x + bw + 4, y, bw, 20).build());
        addRenderableWidget(Button.builder(Component.literal("§cStop"), btn -> b.stop())
                .bounds(x + 2 * (bw + 4), y, bw, 20).build());
        y += 26;

        // ---- auction house ----
        buyButton = addRenderableWidget(Button.builder(Component.literal(buyLabel(cfg)), btn -> {
            cfg.autoBuy = !cfg.autoBuy;
            cfg.save();
            btn.setMessage(Component.literal(buyLabel(cfg)));
        }).bounds(x, y, w, 18).build());
        y += 22;

        priceBox = new EditBox(this.font, x + 150, y, w - 150, 18, Component.literal("Max price per item"));
        priceBox.setValue(trim(cfg.maxUnitPrice));
        priceBox.setResponder(s -> {
            try {
                cfg.maxUnitPrice = Double.parseDouble(s.trim());
                cfg.save();
            } catch (NumberFormatException ignored) { }
        });
        addRenderableWidget(priceBox);
        priceLabelY = y + 5;
        priceLabelX = x;
        statusY = y + 26;
        statusX = x;
    }

    private int priceLabelX, priceLabelY, statusX, statusY;

    private static String buyLabel(Config cfg) {
        return "Auto-buy from AH (cheapest): " + (cfg.autoBuy ? "§aON" : "§cOFF");
    }

    private static String originLabel(Builder b) {
        BlockPos o = b.origin();
        return o == null ? "Set origin to where I'm standing" : "Origin: " + o.toShortString() + "  (click to move here)";
    }

    private static String trim(double v) {
        return v == Math.floor(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    private void loadSchematic(String name) {
        try {
            Schematic s = Schematic.load(AutoBuilderMod.schematicsDir().resolve(name));
            AutoBuilderMod.builder().setSchematic(s);
            if (originButtonNeedsOrigin()) { /* user still has to press the origin button */ }
            selected = name;
            message = "Loaded " + name + ": " + s.blocks.size() + " blocks (" + s.sizeX + "x" + s.sizeY + "x" + s.sizeZ + ")";
            rebuildWidgets();
        } catch (Exception e) {
            message = "§cCould not load " + name + ": " + e.getMessage();
            AutoBuilderMod.LOGGER.warn("load failed", e);
        }
    }

    private boolean originButtonNeedsOrigin() {
        return AutoBuilderMod.builder().origin() == null;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (key == GLFW.GLFW_KEY_RIGHT_SHIFT && !(priceBox != null && priceBox.isFocused())) {
            onClose();
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        super.render(g, mouseX, mouseY, partial);
        Builder b = AutoBuilderMod.builder();

        g.drawCenteredString(this.font, "§6Auto Builder", this.width / 2, 12, 0xFFFFFF);
        g.drawString(this.font, "Max price per item:", priceLabelX, priceLabelY, 0xFFFFFF, true);
        if (AutoBuilderMod.schematicNames().isEmpty()) {
            g.drawCenteredString(this.font, "§7Put .litematic / .schem files in .minecraft/" + AutoBuilderMod.config().schematicsDir,
                    this.width / 2, 34, 0xFFFFFF);
        }

        int y = statusY;
        int x = statusX;
        g.drawString(this.font, "§7State: §a" + b.state + " §7- §f" + b.status, x, y, 0xFFFFFF, true);
        y += 11;
        g.drawString(this.font, "§7Placed §f" + b.placed() + "  §7Remaining §f" + b.remaining()
                + "  §7Skipped §c" + b.failed(), x, y, 0xFFFFFF, true);
        y += 11;
        String note = !message.isEmpty() ? message : b.lastMessage;
        if (!note.isEmpty()) {
            g.drawString(this.font, "§e" + note, x, y, 0xFFFFFF, true);
            y += 11;
        }
        y += 3;
        Map<Item, Integer> need = b.materialsNeeded();
        if (!need.isEmpty()) {
            g.drawString(this.font, "§7Still needed (have):", x, y, 0xFFFFFF, true);
            y += 11;
            int shown = 0;
            for (Map.Entry<Item, Integer> e : need.entrySet()) {
                if (shown++ >= 6) {
                    g.drawString(this.font, "§8...and " + (need.size() - 6) + " more", x, y, 0xFFFFFF, true);
                    break;
                }
                int have = AuctionBuyer.count(Minecraft.getInstance(), e.getKey());
                String col = have >= e.getValue() ? "§a" : "§c";
                g.drawString(this.font, " " + new ItemStack(e.getKey()).getHoverName().getString() + " x" + e.getValue()
                        + " " + col + "(" + have + ")", x, y, 0xFFFFFF, true);
                y += 10;
            }
        }
    }
}
