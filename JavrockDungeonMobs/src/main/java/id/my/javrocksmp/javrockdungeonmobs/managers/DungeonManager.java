package id.my.javrocksmp.javrockdungeonmobs.managers;

import id.my.javrocksmp.javrockdungeonmobs.JavrockDungeonMobs;
import id.my.javrocksmp.javrockdungeonmobs.models.BoundingBox;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.*;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.*;

public class DungeonManager {

    private final JavrockDungeonMobs plugin;
    public final NamespacedKey mobLevelKey;
    public final NamespacedKey isBossKey;

    private final Map<Integer, Set<UUID>> activeMinions = new HashMap<>();
    private final Map<Integer, UUID> activeBoss = new HashMap<>();
    private final Map<Integer, BossBar> bossBars = new HashMap<>();
    private final Map<Integer, Boolean> floorCleared = new HashMap<>();
    private final Map<Integer, Long> floorCooldownUntil = new HashMap<>();
    private final Map<Integer, Long> portalActiveUntil = new HashMap<>();
    private final Map<Integer, Map<Location, BlockData>> portalBackupBlocks = new HashMap<>();
    private final Map<UUID, Double> virtualMaxHealth = new HashMap<>();
    private final Map<UUID, Double> virtualCurrentHealth = new HashMap<>();
    private final Map<UUID, Double> virtualDamageReduction = new HashMap<>();

    public DungeonManager(JavrockDungeonMobs plugin) {
        this.plugin = plugin;
        this.mobLevelKey = new NamespacedKey(plugin, "dungeon_mob_level");
        this.isBossKey = new NamespacedKey(plugin, "dungeon_is_boss");
    }

    public void startTasks() {
        new BukkitRunnable() {
            @Override
            public void run() {
                ZoneManager zm = plugin.getZoneManager();
                InventoryManager im = plugin.getInventoryManager();
                PlayerDataManager pdm = plugin.getPlayerDataManager();

                for (Player p : Bukkit.getOnlinePlayers()) {
                    Location loc = p.getLocation();
                    int dgLevel = zm.getDungeonLevelAt(loc);
                    boolean inSafe = zm.isInSafeZone(loc);

                    if (dgLevel != -1 || inSafe) {
                        if (!im.isInDungeonMode(p.getUniqueId())) {
                            pdm.setPreDungeonLocation(p.getUniqueId(), loc);
                        }
                        im.switchToDungeonInventory(p);
                        if (dgLevel != -1) {
                            pdm.markEntered(p.getUniqueId());
                            int prevCp = pdm.getCheckpoint(p.getUniqueId());
                            pdm.checkAndGrantCheckpoint(p.getUniqueId(), dgLevel);
                            if (pdm.getCheckpoint(p.getUniqueId()) > prevCp) {
                                p.sendMessage(plugin.msg("checkpoint-reached").replace("%level%", String.valueOf(dgLevel)));
                                p.playSound(loc, Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1.2f);
                            }

                            long cdUntil = floorCooldownUntil.getOrDefault(dgLevel, 0L);
                            if (!isFloorActive(dgLevel) && !floorCleared.getOrDefault(dgLevel, false) && System.currentTimeMillis() >= cdUntil) {
                                spawnMinionWave(dgLevel);
                            }
                        }
                    } else {
                        if (im.isInDungeonMode(p.getUniqueId())) {
                            im.switchToOutsideInventory(p);
                        }
                    }

                    for (int targetLvl = 2; targetLvl <= 20; targetLvl++) {
                        if (isPortalOpen(targetLvl)) {
                            Location gateLoc = zm.getGateLocation(targetLvl);
                            if (gateLoc != null && gateLoc.getWorld() != null && gateLoc.getWorld().equals(loc.getWorld()) && gateLoc.distanceSquared(loc) <= 6.25) {
                                Location dest = zm.getDungeonSpawn(targetLvl);
                                if (dest != null) {
                                    p.teleport(dest);
                                    p.playSound(dest, Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1f);
                                    p.sendMessage(plugin.color(plugin.getConfig().getString("settings.prefix") + "&bMemasuki &eᴅᴜɴɢᴇᴏɴ ʟᴇᴠᴇʟ " + targetLvl + "&b!"));
                                }
                            }
                        }
                    }
                }

                if (plugin.getConfig().getBoolean("settings.lock-mobs-in-assigned-zone", true)) {
                    enforceMobZoneBoundaries();
                }

                updateBossBarsAndPortals();
            }
        }.runTaskTimer(plugin, 10L, 10L);
    }

    private void enforceMobZoneBoundaries() {
        ZoneManager zm = plugin.getZoneManager();
        for (int lvl = 1; lvl <= 20; lvl++) {
            BoundingBox box = zm.getDungeonZone(lvl);
            if (box == null) continue;

            Set<UUID> minions = activeMinions.get(lvl);
            if (minions != null) {
                for (UUID id : new ArrayList<>(minions)) {
                    Entity e = Bukkit.getEntity(id);
                    if (e instanceof LivingEntity living && !living.isDead()) {
                        if (!box.contains(living.getLocation()) || living.getLocation().getY() < box.getMinY()) {
                            Location fallback = getSafeFloorLocationInZone(box, lvl, true);
                            if (fallback != null) {
                                living.teleport(fallback);
                            }
                        }
                    }
                }
            }

            UUID bossId = activeBoss.get(lvl);
            if (bossId != null) {
                Entity b = Bukkit.getEntity(bossId);
                if (b instanceof LivingEntity bossLiving && !bossLiving.isDead()) {
                    if (!box.contains(bossLiving.getLocation()) || bossLiving.getLocation().getY() < box.getMinY()) {
                        Location fallback = getSafeFloorLocationInZone(box, lvl, true);
                        if (fallback != null) {
                            bossLiving.teleport(fallback);
                        }
                    }
                }
            }
        }
    }

    private void updateBossBarsAndPortals() {
        ZoneManager zm = plugin.getZoneManager();
        for (int lvl = 1; lvl <= 20; lvl++) {
            UUID bossId = activeBoss.get(lvl);
            BossBar bar = bossBars.get(lvl);
            if (bossId != null && bar != null) {
                Entity ent = Bukkit.getEntity(bossId);
                if (ent instanceof LivingEntity living && !living.isDead()) {
                    double vMax = virtualMaxHealth.getOrDefault(bossId, -1.0);
                    double vCur = virtualCurrentHealth.getOrDefault(bossId, -1.0);
                    if (vMax > 0 && vCur >= 0) {
                        bar.setProgress(Math.max(0.0, Math.min(1.0, vCur / vMax)));
                        String baseTitle = bar.getTitle().split(" \\(")[0];
                        bar.setTitle(baseTitle + plugin.color(" &7(&c" + Math.round(vCur) + "&7/" + Math.round(vMax) + " &b🛡&7)"));
                    } else {
                        AttributeInstance maxHpAttr = living.getAttribute(Attribute.MAX_HEALTH);
                        double maxHp = (maxHpAttr != null && maxHpAttr.getValue() > 0) ? maxHpAttr.getValue() : Math.max(1.0, living.getHealth());
                        bar.setProgress(Math.max(0.0, Math.min(1.0, living.getHealth() / maxHp)));
                    }
                    bar.removeAll();
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        if (zm.getDungeonLevelAt(p.getLocation()) == lvl) {
                            bar.addPlayer(p);
                        }
                    }
                } else {
                    bar.removeAll();
                    bossBars.remove(lvl);
                    activeBoss.remove(lvl);
                }
            }

            if (lvl >= 2 && isPortalOpen(lvl)) {
                Location g = zm.getGateLocation(lvl);
                if (g != null && g.getWorld() != null) {
                    g.getWorld().spawnParticle(Particle.PORTAL, g.clone().add(0, 1.2, 0), 35, 0.8, 1.2, 0.8, 0.15);
                    g.getWorld().spawnParticle(Particle.END_ROD, g.clone().add(0, 1.2, 0), 8, 0.6, 1.0, 0.6, 0.02);
                }
            }
        }
    }

    public boolean isFloorActive(int level) {
        Set<UUID> minions = activeMinions.get(level);
        if (minions != null) {
            minions.removeIf(id -> {
                Entity e = Bukkit.getEntity(id);
                return e == null || e.isDead();
            });
            if (!minions.isEmpty()) return true;
        }
        UUID bossId = activeBoss.get(level);
        if (bossId != null) {
            Entity b = Bukkit.getEntity(bossId);
            if (b != null && !b.isDead()) return true;
        }
        return false;
    }

    private EntityType parseEntityTypeSafe(String typeStr, EntityType fallback) {
        if (typeStr == null || typeStr.isBlank()) return fallback;
        String normalized = typeStr.trim().toUpperCase(Locale.ROOT);
        if (normalized.equals("REVENGER") || normalized.equals("REVANGER")) {
            return EntityType.RAVAGER;
        }
        try {
            EntityType parsed = EntityType.valueOf(normalized);
            if (parsed.isSpawnable() && parsed.isAlive()) {
                return parsed;
            }
            return fallback;
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }

    public boolean spawnMinionWave(int level) {
        BoundingBox box = plugin.getZoneManager().getDungeonZone(level);
        if (box == null) {
            plugin.getLogger().warning("Zona Dungeon Level " + level + " belum diset (/dgpos1 & /dgpos2).");
            return false;
        }

        clearFloorEntities(level);
        floorCleared.put(level, false);

        int baseCount = plugin.getConfig().getInt("settings.base-mobs-per-floor", 50);
        int extraPerLvl = plugin.getConfig().getInt("settings.extra-mobs-per-level", 1);
        int count = baseCount + (level * extraPerLvl);

        double hp = plugin.getConfig().getDouble("settings.base-mob-health", 30.0)
                + (level - 1) * plugin.getConfig().getDouble("settings.health-per-level", 18.0);
        double dmg = plugin.getConfig().getDouble("settings.base-mob-damage", 5.0)
                + (level - 1) * plugin.getConfig().getDouble("settings.damage-per-level", 2.2);

        ConfigurationSection floorSec = plugin.getConfig().getConfigurationSection("floors." + level);
        String mobName = floorSec != null ? floorSec.getString("mob-name", "&7[Lv." + level + "] &fDungeon Mob") : "&7[Lv." + level + "] &fDungeon Mob";
        String typeStr = floorSec != null ? floorSec.getString("mob-type", "ZOMBIE") : "ZOMBIE";
        EntityType type = parseEntityTypeSafe(typeStr, EntityType.ZOMBIE);

        Set<UUID> spawned = new HashSet<>();
        boolean requireSolid = plugin.getConfig().getBoolean("settings.require-solid-floor", true);
        int radius = plugin.getConfig().getInt("settings.min-solid-platform-radius", 1);
        int maxAttempts = plugin.getConfig().getInt("settings.max-spawn-attempts-per-mob", 40);
        int floorY = box.getMinY() + 1;

        for (int i = 0; i < count; i++) {
            Location spawnLoc = requireSolid
                    ? box.findValidPlatformPoint(radius, maxAttempts, null)
                    : box.getRandomFloorPoint(floorY);
            if (spawnLoc == null || spawnLoc.getWorld() == null) continue;
            if (plugin.getZoneManager().isInSafeZone(spawnLoc)) continue;

            try {
                Entity ent = spawnLoc.getWorld().spawnEntity(spawnLoc, type, CreatureSpawnEvent.SpawnReason.CUSTOM);
                if (ent instanceof LivingEntity living) {
                    configureMobStats(living, mobName, hp, dmg, level, false);
                    spawned.add(living.getUniqueId());
                }
            } catch (Exception ex) {
                plugin.getLogger().warning("Gagal spawn minion level " + level + " (" + type + "): " + ex.getMessage());
            }
        }
        if (spawned.isEmpty()) {
            plugin.getLogger().warning("Tidak ditemukan lantai solid 3x3 di Zona Dungeon Level " + level + " sehingga monster tidak di-spawn.");
            return false;
        }
        activeMinions.put(level, spawned);
        return true;
    }

    public boolean spawnDungeonBoss(int level) {
        try {
            clearFloorEntities(level);
            floorCleared.put(level, false);

            BoundingBox box = plugin.getZoneManager().getDungeonZone(level);
            Location spawnLoc = null;
            if (box != null) {
                spawnLoc = getSafeFloorLocationInZone(box, level, true);
            } else {
                spawnLoc = plugin.getZoneManager().getDungeonSpawn(level);
            }

            if (spawnLoc == null || spawnLoc.getWorld() == null) {
                plugin.getLogger().warning("Gagal spawn Boss Level " + level + ": Zona (/dgpos1 & /dgpos2) maupun titik spawn (/setdg) belum diset.");
                return false;
            }

            if (!spawnLoc.getChunk().isLoaded()) {
                spawnLoc.getChunk().load(true);
            }

            double bossHp = plugin.getConfig().getDouble("settings.base-boss-health", 250.0)
                    + (level - 1) * plugin.getConfig().getDouble("settings.boss-health-per-level", 140.0);
            double bossDmg = plugin.getConfig().getDouble("settings.base-boss-damage", 12.0)
                    + (level - 1) * plugin.getConfig().getDouble("settings.boss-damage-per-level", 4.5);

            ConfigurationSection floorSec = plugin.getConfig().getConfigurationSection("floors." + level);
            String bossName = floorSec != null ? floorSec.getString("boss-name", "&c&lDungeon Boss Lv." + level) : "&c&lDungeon Boss Lv." + level;
            String typeStr = floorSec != null ? floorSec.getString("boss-type", "RAVAGER") : "RAVAGER";
            EntityType type = parseEntityTypeSafe(typeStr, EntityType.RAVAGER);

            Entity ent = spawnLoc.getWorld().spawnEntity(spawnLoc, type, CreatureSpawnEvent.SpawnReason.CUSTOM);
            if (!(ent instanceof LivingEntity living)) {
                return false;
            }

            configureMobStats(living, bossName, bossHp, bossDmg, level, true);
            activeBoss.put(level, living.getUniqueId());

            BossBar bar = Bukkit.createBossBar(plugin.color(bossName), BarColor.RED, BarStyle.SEGMENTED_10);
            bar.setProgress(1.0);
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (plugin.getZoneManager().getDungeonLevelAt(p.getLocation()) == level) {
                    bar.addPlayer(p);
                }
            }
            bossBars.put(level, bar);

            String announce = plugin.msg("boss-spawn")
                    .replace("%boss%", plugin.color(bossName))
                    .replace("%level%", String.valueOf(level));
            Bukkit.broadcastMessage(announce);
            return true;
        } catch (Exception ex) {
            plugin.getLogger().severe("Error saat spawnDungeonBoss(" + level + "): " + ex.getMessage());
            ex.printStackTrace();
            return false;
        }
    }

    private void configureMobStats(LivingEntity living, String rawName, double hp, double dmg, int level, boolean isBoss) {
        living.setCustomName(plugin.color(rawName));
        living.setCustomNameVisible(true);
        living.setRemoveWhenFarAway(false);

        AttributeInstance maxHpAttr = living.getAttribute(Attribute.MAX_HEALTH);
        double attrMax = (maxHpAttr != null) ? Math.max(1.0, 1024.0) : 1024.0;
        double safeHp = Math.max(1.0, hp);
        double clampedHp = Math.min(safeHp, attrMax);

        if (maxHpAttr != null) {
            maxHpAttr.setBaseValue(clampedHp);
            living.setHealth(clampedHp);
        }

        if (isBoss && safeHp > attrMax) {
            double ratio = attrMax / safeHp;
            double dr = Math.max(0.0, Math.min(0.92, 1.0 - ratio));
            virtualMaxHealth.put(living.getUniqueId(), safeHp);
            virtualCurrentHealth.put(living.getUniqueId(), safeHp);
            virtualDamageReduction.put(living.getUniqueId(), dr);
        } else {
            virtualMaxHealth.remove(living.getUniqueId());
            virtualCurrentHealth.remove(living.getUniqueId());
            virtualDamageReduction.remove(living.getUniqueId());
        }
        AttributeInstance dmgAttr = living.getAttribute(Attribute.ATTACK_DAMAGE);
        if (dmgAttr != null) {
            dmgAttr.setBaseValue(Math.max(0.0, dmg));
        }
        if (isBoss) {
            AttributeInstance scaleAttr = living.getAttribute(Attribute.SCALE);
            if (scaleAttr != null) {
                double scale = plugin.getConfig().getDouble("settings.boss-scale-multiplier", 2.0);
                scaleAttr.setBaseValue(Math.max(0.5, Math.min(4.0, scale)));
            }
        }

        living.getPersistentDataContainer().set(mobLevelKey, PersistentDataType.INTEGER, level);
        living.getPersistentDataContainer().set(isBossKey, PersistentDataType.BYTE, (byte) (isBoss ? 1 : 0));
    }

    public void onDungeonMobDeath(LivingEntity entity, Player killer) {
        Integer lvl = entity.getPersistentDataContainer().get(mobLevelKey, PersistentDataType.INTEGER);
        Byte bossFlag = entity.getPersistentDataContainer().get(isBossKey, PersistentDataType.BYTE);
        if (lvl == null) return;

        boolean isBoss = bossFlag != null && bossFlag == 1;
        if (isBoss) {
            clearVirtualHealth(entity.getUniqueId());
            activeBoss.remove(lvl);
            BossBar bar = bossBars.remove(lvl);
            if (bar != null) bar.removeAll();
            floorCleared.put(lvl, true);
            long respawnDelaySec = plugin.getConfig().getLong("settings.wave-respawn-delay-seconds", 30L);
            floorCooldownUntil.put(lvl, System.currentTimeMillis() + (respawnDelaySec * 1000L));

            String bossName = entity.getCustomName() != null ? entity.getCustomName() : "Boss Level " + lvl;
            String killerName = killer != null ? killer.getName() : "Petualang";

            Bukkit.broadcastMessage(plugin.msg("boss-defeated")
                    .replace("%player%", killerName)
                    .replace("%boss%", bossName)
                    .replace("%level%", String.valueOf(lvl)));

            if (lvl < 20) {
                int nextLvl = lvl + 1;
                openPortal(nextLvl);
                Bukkit.broadcastMessage(plugin.msg("portal-opened")
                        .replace("%next_level%", String.valueOf(nextLvl)));
            }

            Bukkit.getScheduler().runTaskLater(plugin, () -> floorCleared.put(lvl, false), 20L * Math.max(10L, respawnDelaySec));
        } else {
            Set<UUID> minions = activeMinions.get(lvl);
            if (minions != null) {
                minions.remove(entity.getUniqueId());
                minions.removeIf(id -> {
                    Entity e = Bukkit.getEntity(id);
                    return e == null || e.isDead();
                });
                if (minions.isEmpty() && !activeBoss.containsKey(lvl)) {
                    spawnDungeonBoss(lvl);
                }
            }
        }
    }

    public boolean skipMinionsToBoss(int level) {
        return spawnDungeonBoss(level);
    }

    private void buildVerticalEndPortal(Location center, int targetLevel) {
        if (center == null || center.getWorld() == null) return;
        clearVerticalEndPortal(targetLevel);

        World w = center.getWorld();
        int cx = center.getBlockX();
        int cy = center.getBlockY();
        int cz = center.getBlockZ();

        Map<Location, BlockData> backup = new HashMap<>();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = 0; dy <= 2; dy++) {
                Block b = w.getBlockAt(cx + dx, cy + dy, cz);
                backup.put(b.getLocation(), b.getBlockData().clone());
                b.setType(Material.END_PORTAL, false);
            }
        }
        portalBackupBlocks.put(targetLevel, backup);
    }

    private void clearVerticalEndPortal(int targetLevel) {
        Map<Location, BlockData> backup = portalBackupBlocks.remove(targetLevel);
        if (backup == null) return;
        for (Map.Entry<Location, BlockData> entry : backup.entrySet()) {
            Location loc = entry.getKey();
            if (loc.getWorld() != null) {
                loc.getBlock().setBlockData(entry.getValue(), false);
            }
        }
    }

    public void openPortal(int targetLevel) {
        long durationSec = plugin.getConfig().getLong("settings.portal-open-seconds", 120L);
        long expiry = durationSec <= 0 ? Long.MAX_VALUE : System.currentTimeMillis() + (durationSec * 1000L);
        portalActiveUntil.put(targetLevel, expiry);
        Location g = plugin.getZoneManager().getGateLocation(targetLevel);
        if (g != null) {
            buildVerticalEndPortal(g, targetLevel);
        }
    }

    public void closeAllPortals() {
        Set<Integer> keys = new HashSet<>(portalActiveUntil.keySet());
        keys.addAll(portalBackupBlocks.keySet());
        for (Integer lvl : keys) {
            clearVerticalEndPortal(lvl);
        }
        portalActiveUntil.clear();
    }

    public boolean isPortalOpen(int targetLevel) {
        Long until = portalActiveUntil.get(targetLevel);
        if (until == null) return false;
        if (System.currentTimeMillis() > until) {
            portalActiveUntil.remove(targetLevel);
            clearVerticalEndPortal(targetLevel);
            return false;
        }
        return true;
    }

    public void clearFloorEntities(int level) {
        Set<UUID> minions = activeMinions.remove(level);
        if (minions != null) {
            for (UUID id : minions) {
                Entity e = Bukkit.getEntity(id);
                if (e != null) e.remove();
            }
        }
        UUID bossId = activeBoss.remove(level);
        if (bossId != null) {
            clearVirtualHealth(bossId);
            Entity b = Bukkit.getEntity(bossId);
            if (b != null) b.remove();
        }
        BossBar bar = bossBars.remove(level);
        if (bar != null) bar.removeAll();
    }

    private Location getSafeFloorLocationInZone(BoundingBox box, int level, boolean allowFallbackToSpawnOrCenter) {
        boolean requireSolid = plugin.getConfig().getBoolean("settings.require-solid-floor", true);
        int radius = plugin.getConfig().getInt("settings.min-solid-platform-radius", 1);
        int maxAttempts = plugin.getConfig().getInt("settings.max-spawn-attempts-per-mob", 40);

        Location configuredSpawn = plugin.getZoneManager().getDungeonSpawn(level);
        if (configuredSpawn != null && box.contains(configuredSpawn)) {
            if (!requireSolid || box.isValidSpawnPlatform(
                    configuredSpawn.getWorld(),
                    configuredSpawn.getBlockX(),
                    configuredSpawn.getBlockY(),
                    configuredSpawn.getBlockZ(),
                    radius)) {
                return configuredSpawn;
            }
        }
        if (requireSolid) {
            Location valid = box.findValidPlatformPoint(radius, maxAttempts, null);
            if (valid != null) return valid;
        }
        if (allowFallbackToSpawnOrCenter) {
            if (configuredSpawn != null && box.contains(configuredSpawn)) return configuredSpawn;
            return box.getCenter();
        }
        return configuredSpawn != null ? configuredSpawn : box.getCenter();
    }


    public boolean hasVirtualHealth(UUID uuid) {
        return virtualMaxHealth.containsKey(uuid);
    }

    public double applyVirtualDamage(LivingEntity boss, double incomingDamage) {
        UUID id = boss.getUniqueId();
        Double vMax = virtualMaxHealth.get(id);
        Double vCur = virtualCurrentHealth.get(id);
        if (vMax == null || vCur == null) return incomingDamage;

        double dr = virtualDamageReduction.getOrDefault(id, 0.0);
        double reducedDamage = Math.max(0.5, incomingDamage * (1.0 - dr));
        double nextHp = vCur - reducedDamage;

        if (nextHp <= 0.0) {
            virtualCurrentHealth.put(id, 0.0);
            clearVirtualHealth(id);
            return boss.getHealth() + 10.0; // Allow normal death & drop flow
        }

        virtualCurrentHealth.put(id, nextHp);
        AttributeInstance maxHpAttr = boss.getAttribute(Attribute.MAX_HEALTH);
        double attrMax = (maxHpAttr != null) ? maxHpAttr.getValue() : boss.getHealth();
        double syncedHp = Math.max(1.0, Math.min(attrMax, (nextHp / vMax) * attrMax));
        boss.setHealth(syncedHp);
        return 0.0;
    }

    public void clearVirtualHealth(UUID uuid) {
        virtualMaxHealth.remove(uuid);
        virtualCurrentHealth.remove(uuid);
        virtualDamageReduction.remove(uuid);
    }

    public void cleanupAll() {
        for (int i = 1; i <= 20; i++) {
            clearFloorEntities(i);
        }
        closeAllPortals();
    }
}
