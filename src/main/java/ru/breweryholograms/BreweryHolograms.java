package ru.breweryholograms;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BrewingStand;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.lang.reflect.Method;
import java.util.*;

public class BreweryHolograms extends JavaPlugin {

    private final MiniMessage miniMessage = MiniMessage.miniMessage();
    private NamespacedKey holoKey;
    private BukkitTask scanTask;
    private final Map<Location, TextDisplay> activeHolograms = new HashMap<>();

    private Class<?> bCauldronClass;
    private Class<?> barrelClass;
    private Class<?> brewClass;
    private Method getCauldronMethod;
    private Method getCauldronStateMethod;
    private Method getBarrelByBlockMethod;
    private Method getBarrelInvMethod;
    private Method getBarrelTimeMethod;
    private Method getBrewFromItemMethod;
    private Method getDistillRunsMethod;
    private Method getAgeTimeMethod;
    private Method getCurrentRecipeMethod;
    private Method getRecipeNameMethod;
    private boolean apiReady = false;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        holoKey = new NamespacedKey(this, "brewery_holo");
        initBreweryReflection();
        cleanupOrphanedHolograms();
        startTask();
        getLogger().info("BreweryHolograms успешно запущен!");
    }

    @Override
    public void onDisable() {
        if (scanTask != null) scanTask.cancel();
        removeAllHolograms();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("bholo")) {
            reloadConfig();
            if (scanTask != null) scanTask.cancel();
            removeAllHolograms();
            startTask();
            sender.sendMessage(miniMessage.deserialize("<green>[BreweryHolograms] Конфигурация перезагружена!"));
            return true;
        }
        return false;
    }

    private void initBreweryReflection() {
        try {
            bCauldronClass = Class.forName("com.dre.brewery.BCauldron");
            barrelClass = Class.forName("com.dre.brewery.Barrel");
            brewClass = Class.forName("com.dre.brewery.Brew");

            getCauldronMethod = findMethod(bCauldronClass, "get", Block.class);
            getCauldronStateMethod = findMethod(bCauldronClass, "getState");

            getBarrelByBlockMethod = findMethod(barrelClass, "get", Block.class);
            if (getBarrelByBlockMethod == null) {
                getBarrelByBlockMethod = findMethod(barrelClass, "getBySpout", Block.class);
            }
            getBarrelInvMethod = findMethod(barrelClass, "getInventory");
            getBarrelTimeMethod = findMethod(barrelClass, "getTime");

            getBrewFromItemMethod = findMethod(brewClass, "get", ItemStack.class);
            getDistillRunsMethod = findMethod(brewClass, "getDistillRuns");
            getAgeTimeMethod = findMethod(brewClass, "getAgeTime");
            getCurrentRecipeMethod = findMethod(brewClass, "getCurrentRecipe");

            if (getCurrentRecipeMethod != null) {
                Class<?> recipeClass = getCurrentRecipeMethod.getReturnType();
                getRecipeNameMethod = findMethod(recipeClass, "getName", int.class);
                if (getRecipeNameMethod == null) {
                    getRecipeNameMethod = findMethod(recipeClass, "getName");
                }
            }
            apiReady = true;
        } catch (Exception e) {
            getLogger().warning("Не удалось инициализировать часть API BreweryX: " + e.getMessage());
        }
    }

    private Method findMethod(Class<?> clazz, String name, Class<?>... params) {
        try {
            Method m = clazz.getMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException e) {
            for (Method m : clazz.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == params.length) {
                    m.setAccessible(true);
                    return m;
                }
            }
            return null;
        }
    }

    private void startTask() {
        long interval = getConfig().getLong("update-interval-ticks", 20L);
        scanTask = Bukkit.getScheduler().runTaskTimer(this, this::tickScan, 20L, interval);
    }
    private void tickScan() {
        if (!apiReady) return;
        int radius = getConfig().getInt("scan-radius", 24);
        Set<Location> validLocations = new HashSet<>();

        for (Player player : Bukkit.getOnlinePlayers()) {
            Location pLoc = player.getLocation();
            World world = pLoc.getWorld();
            if (world == null) continue;

            int minX = pLoc.getBlockX() - radius;
            int maxX = pLoc.getBlockX() + radius;
            int minY = Math.max(world.getMinHeight(), pLoc.getBlockY() - radius);
            int maxY = Math.min(world.getMaxHeight() - 1, pLoc.getBlockY() + radius);
            int minZ = pLoc.getBlockZ() - radius;
            int maxZ = pLoc.getBlockZ() + radius;

            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (!world.isChunkLoaded(x >> 4, z >> 4)) continue;
                    for (int y = minY; y <= maxY; y++) {
                        Block block = world.getBlockAt(x, y, z);
                        Material type = block.getType();

                        if (type == Material.WATER_CAULDRON && getConfig().getBoolean("cauldron.enabled", true)) {
                            String text = processCauldron(block);
                            if (text != null) {
                                Location loc = block.getLocation();
                                validLocations.add(loc);
                                updateHologram(loc, getConfig().getDouble("cauldron.offset-y", 1.25), text);
                            }
                        } else if (type == Material.BREWING_STAND && getConfig().getBoolean("brewing-stand.enabled", true)) {
                            String text = processBrewingStand(block);
                            if (text != null) {
                                Location loc = block.getLocation();
                                validLocations.add(loc);
                                updateHologram(loc, getConfig().getDouble("brewing-stand.offset-y", 1.35), text);
                            }
                        } else if (isBarrelPart(type) && getConfig().getBoolean("barrel.enabled", true)) {
                            String text = processBarrel(block);
                            if (text != null) {
                                Location loc = block.getLocation();
                                validLocations.add(loc);
                                updateHologram(loc, getConfig().getDouble("barrel.offset-y", 1.45), text);
                            }
                        }
                    }
                }
            }
        }

        Iterator<Map.Entry<Location, TextDisplay>> it = activeHolograms.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Location, TextDisplay> entry = it.next();
            if (!validLocations.contains(entry.getKey()) || !entry.getValue().isValid()) {
                if (entry.getValue().isValid()) entry.getValue().remove();
                it.remove();
            }
        }
    }

    private boolean isBarrelPart(Material type) {
        return type == Material.BARREL || type.name().endsWith("_SIGN") || type.name().endsWith("_WALL_SIGN");
    }

    private String processCauldron(Block block) {
        try {
            if (getCauldronMethod == null || getCauldronStateMethod == null) return null;
            Object cauldron = getCauldronMethod.invoke(null, block);
            if (cauldron == null) return null;

            int state = ((Number) getCauldronStateMethod.invoke(cauldron)).intValue();
            if (state <= 0) return null;

            String formattedTime = String.format("%02d:00", state);
            return getConfig().getString("cauldron.format", "<gold>⏳ Варка: <yellow>{time}")
                    .replace("{time}", formattedTime)
                    .replace("{minutes}", String.valueOf(state));
        } catch (Exception ignored) {
            return null;
        }
    }

    private String processBrewingStand(Block block) {
        try {
            if (!(block.getState() instanceof BrewingStand stand)) return null;
            int maxRuns = -1;
            boolean hasBrew = false;

            for (int i = 0; i < 3; i++) {
                ItemStack item = stand.getInventory().getItem(i);
                if (item == null || item.getType().isAir()) continue;
                Object brew = getBrewFromItemMethod != null ? getBrewFromItemMethod.invoke(null, item) : null;
                if (brew != null) {
                    hasBrew = true;
                    if (getDistillRunsMethod != null) {
                        int runs = ((Number) getDistillRunsMethod.invoke(brew)).intValue();
                        if (runs > maxRuns) maxRuns = runs;
                    }
                }
            }

            if (!hasBrew) return null;
            if (maxRuns <= 0) {
                return getConfig().getString("brewing-stand.empty-format", "<gray>⚗️ Ожидает дистилляции");
            }
            return getConfig().getString("brewing-stand.format", "<aqua>⚗️ Дистилляция: <white>{runs} цикл(ов)")
                    .replace("{runs}", String.valueOf(maxRuns));
        } catch (Exception ignored) {
            return null;
        }
    }
    private String processBarrel(Block block) {
        try {
            if (getBarrelByBlockMethod == null || getBarrelInvMethod == null) return null;
            Object barrel = getBarrelByBlockMethod.invoke(null, block);
            if (barrel == null) return null;

            Inventory inv = (Inventory) getBarrelInvMethod.invoke(barrel);
            if (inv == null) return null;

            float barrelTime = 0f;
            if (getBarrelTimeMethod != null) {
                Object t = getBarrelTimeMethod.invoke(barrel);
                if (t instanceof Number num) barrelTime = num.floatValue();
            }

            List<String> drinkNames = new ArrayList<>();
            float maxAge = barrelTime;

            for (ItemStack item : inv.getContents()) {
                if (item == null || item.getType().isAir()) continue;
                Object brew = getBrewFromItemMethod != null ? getBrewFromItemMethod.invoke(null, item) : null;
                if (brew != null) {
                    String name = extractDrinkName(brew, item);
                    if (!drinkNames.contains(name)) drinkNames.add(name);

                    if (getAgeTimeMethod != null) {
                        float age = ((Number) getAgeTimeMethod.invoke(brew)).floatValue();
                        if (age > maxAge) maxAge = age;
                    }
                }
            }

            if (drinkNames.isEmpty()) return null;

            String ageStr = String.format("%.1f г.", maxAge);
            if (drinkNames.size() == 1) {
                return getConfig().getString("barrel.format", "<light_purple>🍷 {drink} <gray>| <green>Выдержка: <white>{age}")
                        .replace("{drink}", drinkNames.get(0))
                        .replace("{age}", ageStr);
            } else {
                return getConfig().getString("barrel.multi-format", "<light_purple>🍷 Напитков: <white>{count} шт. <gray>| <green>Выдержка: <white>{age}")
                        .replace("{count}", String.valueOf(drinkNames.size()))
                        .replace("{age}", ageStr);
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    private String extractDrinkName(Object brew, ItemStack item) {
        try {
            if (getCurrentRecipeMethod != null && getRecipeNameMethod != null) {
                Object recipe = getCurrentRecipeMethod.invoke(brew);
                if (recipe != null) {
                    Object res = getRecipeNameMethod.getParameterCount() == 1
                            ? getRecipeNameMethod.invoke(recipe, 5)
                            : getRecipeNameMethod.invoke(recipe);
                    if (res instanceof String s && !s.isEmpty()) {
                        return ChatColor.stripColor(s);
                    }
                }
            }
        } catch (Exception ignored) {}

        if (item.hasItemMeta() && item.getItemMeta().hasDisplayName()) {
            Component comp = item.getItemMeta().displayName();
            if (comp != null) return PlainTextComponentSerializer.plainText().serialize(comp);
        }
        return "Напиток";
    }

    private void updateHologram(Location blockLoc, double offsetY, String rawText) {
        Component textComponent = miniMessage.deserialize(rawText);
        TextDisplay display = activeHolograms.get(blockLoc);

        if (display == null || !display.isValid()) {
            Location spawnLoc = blockLoc.clone().add(0.5, offsetY, 0.5);
            display = blockLoc.getWorld().spawn(spawnLoc, TextDisplay.class, td -> {
                td.setBillboard(Display.Billboard.CENTER);
                td.setSeeThrough(false);
                td.setShadowed(true);
                td.setBackgroundColor(Color.fromARGB(110, 0, 0, 0));
                td.setTransformation(new Transformation(
                        new Vector3f(0, 0, 0),
                        new AxisAngle4f(0, 0, 0, 1),
                        new Vector3f(0.85f, 0.85f, 0.85f),
                        new AxisAngle4f(0, 0, 0, 1)
                ));
                td.getPersistentDataContainer().set(holoKey, PersistentDataType.BYTE, (byte) 1);
            });
            activeHolograms.put(blockLoc, display);
        }
        display.text(textComponent);
    }

    private void removeAllHolograms() {
        for (TextDisplay td : activeHolograms.values()) {
            if (td != null && td.isValid()) td.remove();
        }
        activeHolograms.clear();
        cleanupOrphanedHolograms();
    }

    private void cleanupOrphanedHolograms() {
        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntitiesByClass(TextDisplay.class)) {
                if (entity.getPersistentDataContainer().has(holoKey, PersistentDataType.BYTE)) {
                    entity.remove();
                }
            }
        }
    }
}
