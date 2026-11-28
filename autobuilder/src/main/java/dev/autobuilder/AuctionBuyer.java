package dev.autobuilder;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.network.chat.Component;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Buys an item from the auction house GUI. Opens it with the configured command, reads the price from each
 * listing's lore, finds the cheapest price per item across up to maxPages pages, goes back to that page,
 * clicks the listing and then the confirm button.
 *
 * Every server's AH looks a bit different, so the command, price regex and button keywords are in the config.
 */
public class AuctionBuyer {
    private enum S { SEND, WAIT_GUI, SCAN, BUY, CONFIRM, RESULT, WAIT, DONE }

    private final Config cfg;
    private S s = S.DONE;
    private S afterWait = S.DONE;
    private int wait;
    private int timer;

    private Item item;
    private String itemName = "";
    private int targetTotal;
    private int countBefore;
    private int purchases;
    private int lostListings;

    private int page;
    private int bestPage;
    private double bestUnit;
    private boolean navigating;
    private int navTarget;

    public boolean success;
    public String message = "";
    public String status = "";

    public AuctionBuyer(Config cfg) {
        this.cfg = cfg;
    }

    public boolean isFinished() {
        return s == S.DONE;
    }

    public Item item() {
        return item;
    }

    public void start(Minecraft mc, Item item, int need) {
        this.item = item;
        this.itemName = new ItemStack(item).getHoverName().getString();
        this.targetTotal = count(mc, item) + Math.max(1, need);
        this.purchases = 0;
        this.lostListings = 0;
        this.success = false;
        this.message = "";
        beginCycle();
    }

    public void cancel(Minecraft mc) {
        if (mc.player != null && mc.screen != null) mc.player.closeContainer();
        s = S.DONE;
    }

    private void beginCycle() {
        page = 0;
        bestPage = 0;
        bestUnit = Double.POSITIVE_INFINITY;
        navigating = false;
        timer = 0;
        s = S.SEND;
    }

    private void fail(Minecraft mc, String why) {
        success = purchases > 0;
        message = why;
        if (mc.player != null && mc.screen != null) mc.player.closeContainer();
        s = S.DONE;
    }

    private void waitThen(S next, int ticks) {
        afterWait = next;
        wait = ticks;
        s = S.WAIT;
    }

    // ------------------------------------------------------------------ tick

    public void tick(Minecraft mc) {
        if (mc.player == null || mc.gameMode == null) {
            s = S.DONE;
            return;
        }
        timer++;
        status = "AH: " + itemName + " (" + s.name().toLowerCase(Locale.ROOT) + ")";

        switch (s) {
            case SEND -> {
                if (mc.screen != null) mc.player.closeContainer();
                mc.player.connection.sendCommand(cfg.ahCommand.replace("{name}", itemName));
                timer = 0;
                s = S.WAIT_GUI;
            }
            case WAIT_GUI -> {
                if (menu(mc) != null) {
                    waitThen(S.SCAN, cfg.guiDelayTicks);
                } else if (timer > cfg.guiTimeoutTicks) {
                    fail(mc, "AH did not open - check ahCommand in the config");
                }
            }
            case WAIT -> {
                if (--wait <= 0) {
                    timer = 0;
                    s = afterWait;
                }
            }
            case SCAN -> scan(mc);
            case BUY -> buy(mc);
            case CONFIRM -> confirm(mc);
            case RESULT -> result(mc);
            case DONE -> { }
        }
    }

    private void scan(Minecraft mc) {
        ChestMenu m = menu(mc);
        if (m == null) {
            fail(mc, "AH closed unexpectedly");
            return;
        }
        if (navigating) { // we came back to go to the best page
            if (page < navTarget) {
                if (!clickByName(mc, m, cfg.nextPageKeyword)) {
                    fail(mc, "Could not get back to the cheapest page");
                    return;
                }
                page++;
                waitThen(S.SCAN, cfg.guiDelayTicks);
            } else {
                navigating = false;
                s = S.BUY;
            }
            return;
        }

        double pageBest = bestOnPage(m)[1];
        if (pageBest < bestUnit) {
            bestUnit = pageBest;
            bestPage = page;
        }

        boolean canNext = page + 1 < cfg.maxPages && findByName(m, cfg.nextPageKeyword) != null;
        if (canNext) {
            clickByName(mc, m, cfg.nextPageKeyword);
            page++;
            waitThen(S.SCAN, cfg.guiDelayTicks);
            return;
        }

        // finished scanning
        if (Double.isInfinite(bestUnit)) {
            fail(mc, "No " + itemName + " listed on the AH");
            return;
        }
        if (bestUnit > cfg.maxUnitPrice) {
            fail(mc, "Cheapest " + itemName + " is " + fmt(bestUnit) + " each (limit " + fmt(cfg.maxUnitPrice) + ")");
            return;
        }
        if (bestPage == page) {
            s = S.BUY;
        } else { // reopen and walk to the best page
            navigating = true;
            navTarget = bestPage;
            page = 0;
            mc.player.closeContainer();
            timer = 0;
            s = S.SEND;
        }
    }

    private void buy(Minecraft mc) {
        ChestMenu m = menu(mc);
        if (m == null) {
            fail(mc, "AH closed unexpectedly");
            return;
        }
        double[] best = bestOnPage(m);
        if (best[0] < 0) { // listing was bought by someone else - start over
            if (++lostListings > 5) {
                fail(mc, "Listings keep disappearing before I can buy them");
                return;
            }
            beginCycle();
            return;
        }
        countBefore = count(mc, item);
        click(mc, m, (int) best[0]);
        timer = 0;
        waitThen(S.CONFIRM, cfg.guiDelayTicks);
    }

    private void confirm(Minecraft mc) {
        if (count(mc, item) > countBefore) { // server bought it instantly, no confirm screen
            s = S.RESULT;
            return;
        }
        ChestMenu m = menu(mc);
        if (m != null) {
            Slot c = findByName(m, cfg.confirmKeyword);
            if (c != null) {
                click(mc, m, c.index);
                timer = 0;
                waitThen(S.RESULT, cfg.guiDelayTicks);
                return;
            }
        }
        if (timer > cfg.guiTimeoutTicks / 2) fail(mc, "No confirm button found - check confirmKeyword in the config");
    }

    private void result(Minecraft mc) {
        if (count(mc, item) > countBefore) {
            purchases++;
            if (mc.screen != null) mc.player.closeContainer();
            if (count(mc, item) >= targetTotal || purchases >= cfg.maxPurchasesPerRestock) {
                success = true;
                s = S.DONE;
            } else {
                waitThen(S.SEND, 10);
                // reset search state for the next listing
                page = 0;
                bestPage = 0;
                bestUnit = Double.POSITIVE_INFINITY;
                navigating = false;
            }
        } else if (timer > cfg.guiTimeoutTicks) {
            fail(mc, "Purchase was not confirmed by the server (not enough money?)");
        }
    }

    // ------------------------------------------------------------------ GUI helpers

    private static ChestMenu menu(Minecraft mc) {
        if (mc.screen instanceof AbstractContainerScreen<?> scr && scr.getMenu() instanceof ChestMenu cm) return cm;
        return null;
    }

    private void click(Minecraft mc, ChestMenu m, int slot) {
        mc.gameMode.handleInventoryMouseClick(m.containerId, slot, 0, ClickType.PICKUP, mc.player);
    }

    private Slot findByName(ChestMenu m, String keyword) {
        int top = m.getRowCount() * 9;
        String k = keyword.toLowerCase(Locale.ROOT);
        for (int i = 0; i < top; i++) {
            Slot sl = m.slots.get(i);
            ItemStack st = sl.getItem();
            if (st.isEmpty() || (item != null && st.is(item))) continue;
            if (st.getHoverName().getString().toLowerCase(Locale.ROOT).contains(k)) return sl;
        }
        return null;
    }

    private boolean clickByName(Minecraft mc, ChestMenu m, String keyword) {
        Slot sl = findByName(m, keyword);
        if (sl == null) return false;
        click(mc, m, sl.index);
        return true;
    }

    /** returns {slotIndex or -1, unitPrice or +inf} for the cheapest matching listing on this page. */
    private double[] bestOnPage(ChestMenu m) {
        int top = m.getRowCount() * 9;
        double bestPrice = Double.POSITIVE_INFINITY;
        int bestSlot = -1;
        for (int i = 0; i < top; i++) {
            ItemStack st = m.slots.get(i).getItem();
            if (st.isEmpty() || !st.is(item)) continue;
            double total = price(st);
            if (Double.isNaN(total)) continue;
            double unit = cfg.priceIsPerItem ? total : total / Math.max(1, st.getCount());
            if (unit < bestPrice) {
                bestPrice = unit;
                bestSlot = i;
            }
        }
        return new double[]{bestSlot, bestPrice};
    }

    private double price(ItemStack st) {
        ItemLore lore = st.get(DataComponents.LORE);
        if (lore == null) return Double.NaN;
        Pattern p = Pattern.compile(cfg.priceRegex);
        for (Component line : lore.lines()) {
            Matcher mt = p.matcher(line.getString());
            if (!mt.find()) continue;
            try {
                double v = Double.parseDouble(mt.group(1).replace(",", "").replace("_", ""));
                String suf = mt.groupCount() >= 2 && mt.group(2) != null ? mt.group(2).toLowerCase(Locale.ROOT) : "";
                switch (suf) {
                    case "k" -> v *= 1_000d;
                    case "m" -> v *= 1_000_000d;
                    case "b" -> v *= 1_000_000_000d;
                    case "t" -> v *= 1_000_000_000_000d;
                    default -> { }
                }
                return v;
            } catch (NumberFormatException ignored) { }
        }
        return Double.NaN;
    }

    public static int count(Minecraft mc, Item item) {
        if (mc.player == null) return 0;
        Inventory inv = mc.player.getInventory();
        int n = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (st.is(item)) n += st.getCount();
        }
        return n;
    }

    public static String fmt(double v) {
        if (v >= 1_000_000_000) return String.format(Locale.ROOT, "%.2fB", v / 1_000_000_000);
        if (v >= 1_000_000) return String.format(Locale.ROOT, "%.2fM", v / 1_000_000);
        if (v >= 1_000) return String.format(Locale.ROOT, "%.2fK", v / 1_000);
        return String.format(Locale.ROOT, "%.2f", v);
    }
}
