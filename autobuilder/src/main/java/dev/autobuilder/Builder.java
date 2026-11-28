package dev.autobuilder;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The build loop: place blocks from the schematic, restock from the AH when a material runs out. */
public class Builder {
    public enum State { IDLE, BUILDING, PAUSED, BUYING, DONE }

    private static final class Target {
        final BlockPos pos;
        final Block block;
        final Item item;
        int tries;
        int index;
        boolean failed;
        long confirmAt = -1; // tick when we check that the server kept the block

        Target(BlockPos pos, Block block, Item item) {
            this.pos = pos;
            this.block = block;
            this.item = item;
        }
    }

    private final Config cfg;
    private final AuctionBuyer buyer;

    public State state = State.IDLE;
    public String status = "Idle";
    public String action = "-";
    public String lastMessage = "";

    private Schematic schematic;
    private BlockPos origin;
    private final List<Target> targets = new ArrayList<>();
    private final ArrayDeque<Target> awaiting = new ArrayDeque<>();
    private int cursor;
    private int placed;
    private int failedCount;
    private int unsupported;
    private long tick;
    private int cooldown;
    private Item buying;

    public Builder(Config cfg, AuctionBuyer buyer) {
        this.cfg = cfg;
        this.buyer = buyer;
    }

    // ------------------------------------------------------------------ setup

    public void setSchematic(Schematic s) {
        this.schematic = s;
        stop();
        prepare();
    }

    public void setOrigin(BlockPos p) {
        this.origin = p;
        stop();
        prepare();
    }

    public Schematic schematic() {
        return schematic;
    }

    public BlockPos origin() {
        return origin;
    }

    public boolean ready() {
        return schematic != null && origin != null;
    }

    private void prepare() {
        targets.clear();
        awaiting.clear();
        cursor = 0;
        placed = 0;
        failedCount = 0;
        unsupported = 0;
        if (!ready()) return;

        List<Target> list = new ArrayList<>();
        for (Schematic.Entry e : schematic.blocks) {
            Item it = e.block().asItem();
            if (it == Items.AIR) { // water, fire, etc. - no item to place
                unsupported++;
                continue;
            }
            list.add(new Target(origin.offset(e.x(), e.y(), e.z()), e.block(), it));
        }
        // bottom layer first, then a snake pattern so the player moves in lines
        list.sort(Comparator.<Target>comparingInt(t -> t.pos.getY())
                .thenComparingInt(t -> t.pos.getZ())
                .thenComparingInt(t -> (t.pos.getZ() & 1) == 0 ? t.pos.getX() : -t.pos.getX()));
        targets.addAll(list);
        for (int i = 0; i < targets.size(); i++) targets.get(i).index = i;
    }

    // ------------------------------------------------------------------ control

    public void start() {
        if (!ready()) return;
        if (state == State.IDLE || state == State.DONE) prepare();
        state = State.BUILDING;
        status = "Building";
    }

    public void pause(String why) {
        if (state == State.BUYING) buyer.cancel(Minecraft.getInstance());
        if (state != State.IDLE && state != State.DONE) state = State.PAUSED;
        status = "Paused: " + why;
        lastMessage = status;
    }

    public void stop() {
        if (state == State.BUYING) buyer.cancel(Minecraft.getInstance());
        state = State.IDLE;
        status = "Idle";
        action = "-";
    }

    // ------------------------------------------------------------------ info

    public int total() {
        return targets.size();
    }

    public int placed() {
        return placed;
    }

    public int remaining() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return targets.size() - placed;
        int n = 0;
        for (Target t : targets) if (!t.failed && !matches(mc.level, t)) n++;
        return n;
    }

    public int failed() {
        return failedCount;
    }

    public int unsupported() {
        return unsupported;
    }

    /** item -> how many are still needed. */
    public Map<Item, Integer> materialsNeeded() {
        Map<Item, Integer> m = new LinkedHashMap<>();
        Minecraft mc = Minecraft.getInstance();
        for (Target t : targets) {
            if (t.failed) continue;
            if (mc.level != null && matches(mc.level, t)) continue;
            m.merge(t.item, 1, Integer::sum);
        }
        return m;
    }

    // ------------------------------------------------------------------ tick

    public void tick(Minecraft mc) {
        tick++;
        if (state == State.IDLE || state == State.PAUSED || state == State.DONE) return;
        if (mc.player == null || mc.level == null || mc.gameMode == null) {
            pause("not in a world");
            return;
        }

        if (state == State.BUYING) {
            buyer.tick(mc);
            status = buyer.status;
            if (buyer.isFinished()) {
                if (buyer.success) {
                    lastMessage = "Restocked " + new ItemStack(buying).getHoverName().getString();
                    state = State.BUILDING;
                } else {
                    failItem(buying, buyer.message);
                    state = State.BUILDING;
                }
            }
            return;
        }

        processConfirmations(mc);
        build(mc);
    }

    private void build(Minecraft mc) {
        if (mc.screen != null && !(mc.screen instanceof BuilderScreen)) {
            status = "Waiting: close the open GUI";
            return;
        }
        if (cooldown > 0) {
            cooldown--;
            return;
        }

        while (cursor < targets.size() && (targets.get(cursor).failed || matches(mc.level, targets.get(cursor)))) cursor++;
        if (cursor >= targets.size() && awaiting.isEmpty()) {
            state = State.DONE;
            status = "Done - placed " + placed + ", failed " + failedCount;
            lastMessage = status;
            return;
        }
        if (cursor >= targets.size()) {
            status = "Waiting for server confirmation";
            return;
        }

        LocalPlayer p = mc.player;
        Target pick = null;
        Target firstPending = null;
        Direction pickFace = null;
        int limit = Math.min(targets.size(), cursor + cfg.window);
        for (int i = cursor; i < limit; i++) {
            Target t = targets.get(i);
            if (t.failed || matches(mc.level, t)) continue;
            if (!mc.level.hasChunkAt(t.pos)) continue;
            if (firstPending == null) firstPending = t;

            BlockState cur = mc.level.getBlockState(t.pos);
            if (!cur.isAir() && !cur.canBeReplaced()) { // something else is already there
                markFailed(t, "occupied");
                continue;
            }
            Direction face = supportFace(mc.level, t.pos);
            if (face == null) continue;
            Vec3 hit = hitPoint(t.pos, face);
            if (p.getEyePosition().distanceTo(hit) > cfg.reach) continue;
            pick = t;
            pickFace = face;
            break;
        }

        if (pick == null) {
            if (firstPending == null) {
                status = "Waiting for chunks / support blocks";
                return;
            }
            moveToward(mc, firstPending);
            return;
        }

        // material check
        int slot = findSlot(p, pick.item);
        if (slot < 0) {
            Item need = pick.item;
            String nm = new ItemStack(need).getHoverName().getString();
            if (!cfg.autoBuy) {
                pause("missing " + nm + " - add it to your inventory and /autobuild resume");
                return;
            }
            int want = Math.min(remainingOf(mc.level, need), cfg.maxBuyPerItem);
            buying = need;
            buyer.start(mc, need, want);
            state = State.BUYING;
            action = "Buy " + nm;
            lastMessage = "Out of " + nm + " - buying " + want + " from the AH";
            return;
        }
        if (!holdItem(mc, p, slot)) return; // swapping stacks, try again next tick

        // aim, place
        Vec3 hit = hitPoint(pick.pos, pickFace);
        aim(p, hit);
        BlockPos support = pick.pos.relative(pickFace);
        BlockHitResult bhr = new BlockHitResult(hit, pickFace.getOpposite(), support, false);
        mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, bhr);
        p.swing(InteractionHand.MAIN_HAND);

        pick.tries++;
        pick.confirmAt = tick + cfg.confirmTicks;
        awaiting.add(pick);
        status = "Aim / place " + pick.block.getName().getString();
        action = "Place " + pick.block.getName().getString();
        cooldown = cfg.placeDelayTicks;
    }

    /** After a short delay check the server really kept the block, otherwise retry. */
    private void processConfirmations(Minecraft mc) {
        while (!awaiting.isEmpty()) {
            Target t = awaiting.peek();
            if (t.confirmAt > tick) break;
            awaiting.poll();
            t.confirmAt = -1;
            if (matches(mc.level, t)) {
                placed++;
            } else if (t.tries >= cfg.maxRetries) {
                markFailed(t, "server rejected the block");
            } else {
                cursor = Math.min(cursor, t.index); // go back and retry it
            }
        }
    }

    private void markFailed(Target t, String why) {
        if (t.failed) return;
        t.failed = true;
        failedCount++;
        lastMessage = "Skipped " + t.block.getName().getString() + " at " + t.pos.toShortString() + ": " + why;
    }

    private void failItem(Item it, String why) {
        int n = 0;
        for (Target t : targets) {
            if (t.item == it && !t.failed) {
                t.failed = true;
                n++;
            }
        }
        failedCount += n;
        lastMessage = "Cannot get " + new ItemStack(it).getHoverName().getString() + ": " + why + " (skipping " + n + " blocks)";
    }

    // ------------------------------------------------------------------ helpers

    /** A block counts as done if it is placed, or we just placed it and are waiting for confirmation. */
    private boolean matches(Level level, Target t) {
        if (t.confirmAt > tick) return true;
        return level.getBlockState(t.pos).is(t.block);
    }

    private int remainingOf(Level level, Item it) {
        int n = 0;
        for (Target t : targets) if (t.item == it && !t.failed && !matches(level, t)) n++;
        return n;
    }

    private static boolean canClickOn(BlockState s) {
        return !s.isAir() && !s.canBeReplaced();
    }

    /** Direction from the target block to a neighbour we can click on. */
    private Direction supportFace(Level level, BlockPos pos) {
        // prefer clicking the block below (feels natural and works for floors)
        Direction[] order = {Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP};
        for (Direction d : order) {
            if (canClickOn(level.getBlockState(pos.relative(d)))) return d;
        }
        return null;
    }

    private static Vec3 hitPoint(BlockPos target, Direction towardsSupport) {
        BlockPos support = target.relative(towardsSupport);
        Direction faceOfSupport = towardsSupport.getOpposite();
        return Vec3.atCenterOf(support).add(
                faceOfSupport.getStepX() * 0.5,
                faceOfSupport.getStepY() * 0.5,
                faceOfSupport.getStepZ() * 0.5);
    }

    private static void aim(LocalPlayer p, Vec3 target) {
        Vec3 eye = p.getEyePosition();
        double dx = target.x - eye.x, dy = target.y - eye.y, dz = target.z - eye.z;
        double flat = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Mth.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float) -(Mth.atan2(dy, flat) * 180.0 / Math.PI);
        p.setYRot(yaw);
        p.setXRot(Mth.clamp(pitch, -90f, 90f));
    }

    private void moveToward(Minecraft mc, Target t) {
        LocalPlayer p = mc.player;
        if (!cfg.followWhenFlying || !p.getAbilities().flying) {
            status = "Out of reach - move closer to " + t.pos.toShortString() + " (or fly)";
            action = "Move";
            return;
        }
        Vec3 goal = Vec3.atCenterOf(t.pos).add(0, cfg.hoverHeight, 0);
        Vec3 d = goal.subtract(p.position());
        double dist = d.length();
        status = "Moving to " + t.pos.toShortString();
        action = "Move";
        if (dist < 0.6) {
            p.setDeltaMovement(Vec3.ZERO);
            return;
        }
        p.setDeltaMovement(d.normalize().scale(Math.min(0.4, dist)));
    }

    private int findSlot(LocalPlayer p, Item item) {
        Inventory inv = p.getInventory();
        int hb = -1, main = -1;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || !st.is(item)) continue;
            if (i < 9) {
                hb = i;
                break;
            }
            if (i < 36 && main < 0) main = i;
        }
        return hb >= 0 ? hb : main;
    }

    /** Make the item the selected hotbar item. Returns false if a swap was needed and we should wait a tick. */
    private boolean holdItem(Minecraft mc, LocalPlayer p, int slot) {
        Inventory inv = p.getInventory();
        if (slot < 9) {
            if (inv.selected != slot) inv.selected = slot;
            return true;
        }
        int hotbar = cfg.scratchHotbarSlot;
        for (int i = 0; i < 9; i++) {
            if (inv.getItem(i).isEmpty()) {
                hotbar = i;
                break;
            }
        }
        mc.gameMode.handleInventoryMouseClick(p.inventoryMenu.containerId, slot, hotbar, ClickType.SWAP, p);
        inv.selected = hotbar;
        cooldown = 3;
        return false;
    }
}
