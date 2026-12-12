package id.my.javrocksmp.javrockdungeonmobs.listeners;

import id.my.javrocksmp.javrockdungeonmobs.JavrockDungeonMobs;
import id.my.javrocksmp.javrockdungeonmobs.managers.ItemManager;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.concurrent.ThreadLocalRandom;

public class DungeonCombatListener implements Listener {

    private final JavrockDungeonMobs plugin;

    public DungeonCombatListener(JavrockDungeonMobs plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onMobDeath(EntityDeathEvent event) {
        LivingEntity entity = event.getEntity();
        Integer lvl = entity.getPersistentDataContainer().get(plugin.getDungeonManager().mobLevelKey, PersistentDataType.INTEGER);
        if (lvl == null) return;

        Byte bossFlag = entity.getPersistentDataContainer().get(plugin.getDungeonManager().isBossKey, PersistentDataType.BYTE);
        boolean isBoss = bossFlag != null && bossFlag == 1;

        event.getDrops().clear();

        ItemManager im = plugin.getItemManager();
        ConfigurationSection dropsSec = plugin.getConfig().getConfigurationSection("drops");
        if (dropsSec != null) {
            for (String key : dropsSec.getKeys(false)) {
                ConfigurationSection d = dropsSec.getConfigurationSection(key);
                if (d == null) continue;

                boolean bossOnly = d.getBoolean("boss-only", false);
                if (bossOnly && !isBoss) continue;

                int minLvl = d.getInt("min-level", 1);
                if (lvl < minLvl) continue;

                double chance = d.getDouble("chance", 0.5);
                if (isBoss && !bossOnly) {
                    chance = Math.min(1.0, chance * 1.5);
                }

                if (ThreadLocalRandom.current().nextDouble() <= chance) {
                    int minAmt = d.getInt("min-amount", 1);
                    int maxAmt = d.getInt("max-amount", 1);
                    int amt = minAmt >= maxAmt ? minAmt : ThreadLocalRandom.current().nextInt(minAmt, maxAmt + 1);
                    if (isBoss && !bossOnly) amt += 1;

                    ItemStack dropItem = im.createDropItem(key, amt);
                    if (dropItem != null) {
                        event.getDrops().add(dropItem);
                    }
                }
            }
        }

        plugin.getDungeonManager().onDungeonMobDeath(entity, entity.getKiller());
    }
}
