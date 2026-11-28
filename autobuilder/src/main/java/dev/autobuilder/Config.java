package dev.autobuilder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Settings, stored in .minecraft/config/autobuilder.json. Edit the file, then run /autobuild reload. */
public class Config {
    // ---- schematics ----
    /** Folder (relative to .minecraft) that holds .litematic / .schem files. */
    public String schematicsDir = "schematics";

    // ---- building ----
    public double reach = 4.0;           // keep a little under the real 4.5 so anti-cheat stays happy
    public int placeDelayTicks = 2;      // ticks between placements (20 ticks = 1 second)
    public int confirmTicks = 6;         // wait this long for the server to confirm a block
    public int maxRetries = 3;           // retries before a block is marked failed
    public boolean followWhenFlying = true; // fly toward blocks that are out of reach
    public double hoverHeight = 3.0;     // how far above the target to hover while following
    public int scratchHotbarSlot = 8;    // hotbar slot (0-8) used when pulling items out of the inventory
    public int window = 200;             // how many upcoming blocks to look at for something in reach

    // ---- auction house buying ----
    public boolean autoBuy = true;
    /** Command that opens/searches the AH. {name} = item name, e.g. "Oak Leaves". No leading slash. */
    public String ahCommand = "ah {name}";
    /** Finds the price in an item's lore. Group 1 = number, group 2 = optional K/M/B/T suffix. */
    public String priceRegex = "(?i)price\\D{0,12}([0-9][0-9,._]*)\\s*([kmbt]?)";
    /** true if the price in the lore is already per item, false if it is for the whole stack. */
    public boolean priceIsPerItem = false;
    public String confirmKeyword = "confirm"; // name of the confirm button (case-insensitive)
    public String nextPageKeyword = "next";   // name of the next-page button (case-insensitive)
    public int maxPages = 5;                  // AH pages to scan when looking for the cheapest
    public double maxUnitPrice = 1_000_000;   // never pay more than this per item
    public int maxBuyPerItem = 256;           // max items to buy for one material per restock
    public int maxPurchasesPerRestock = 12;   // max AH purchases per restock
    public int guiDelayTicks = 8;             // wait after a GUI opens/changes before reading it
    public int guiTimeoutTicks = 120;

    // ---- load / save ----
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("autobuilder.json");
    }

    public static Config load() {
        Path f = file();
        try {
            if (Files.exists(f)) {
                Config c = GSON.fromJson(Files.readString(f), Config.class);
                if (c != null) return c;
            }
        } catch (Exception e) {
            AutoBuilderMod.LOGGER.warn("Could not read config, using defaults", e);
        }
        Config c = new Config();
        c.save();
        return c;
    }

    public void save() {
        try {
            Files.createDirectories(file().getParent());
            Files.writeString(file(), GSON.toJson(this));
        } catch (IOException e) {
            AutoBuilderMod.LOGGER.warn("Could not save config", e);
        }
    }
}
