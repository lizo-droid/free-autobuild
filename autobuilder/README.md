# Auto Builder (Fabric client mod, Minecraft 1.21.4)

Loads a schematic, builds it block by block, and when a material runs out it buys the cheapest listing from the AH.

## Build
    gradle build        # needs internet; jar ends up in build/libs/autobuilder-1.0.0.jar
Put the jar (plus Fabric API) in .minecraft/mods.

## Use
Press **Right Shift** in game (rebindable in Controls) to open the menu:
1. Click a schematic (.litematic / .schem from .minecraft/schematics/)
2. Stand at the lowest corner of the build and click "Set origin"
3. Start / Pause / Stop; toggle Auto-buy; set the max price per item
The menu also lists the materials you still need.

Progress is read from the world, so after a disconnect just press Start again.

## Tuning the AH (config/autobuilder.json, then /autobuild reload)
ahCommand, priceRegex, priceIsPerItem, confirmKeyword, nextPageKeyword, maxPages, maxUnitPrice.
Every server's AH GUI is different - open yours, hover a listing and compare its lore with priceRegex.

## No Gradle on your PC?
Create a free GitHub repo, upload this folder's contents, open the Actions tab -> "build" -> run it.
Download the jar from the run's "autobuilder-jar" artifact.
