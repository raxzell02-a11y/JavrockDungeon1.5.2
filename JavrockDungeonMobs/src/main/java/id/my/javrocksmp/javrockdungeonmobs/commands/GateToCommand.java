package id.my.javrocksmp.javrockdungeonmobs.commands;

import id.my.javrocksmp.javrockdungeonmobs.JavrockDungeonMobs;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public class GateToCommand implements CommandExecutor {

    private final JavrockDungeonMobs plugin;

    public GateToCommand(JavrockDungeonMobs plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) return true;
        if (args.length < 1) {
            player.sendMessage(plugin.color("&cGunakan: /gateto <2..20>"));
            return true;
        }
        int level;
        try {
            level = Integer.parseInt(args[0]);
        } catch (NumberFormatException e) {
            player.sendMessage(plugin.color("&cMasukkan angka level tujuan 2 sampai 20."));
            return true;
        }
        if (level < 2 || level > 20) {
            player.sendMessage(plugin.color("&cPortal tujuan hanya tersedia untuk level 2 sampai 20."));
            return true;
        }
        plugin.getZoneManager().setGateLocation(level, player.getLocation());
        player.sendMessage(plugin.color("&aTitik spawn portal menuju &eʟᴇᴠᴇʟ " + level + " &aberhasil diatur! (Muncul otomatis setelah Boss Lv." + (level - 1) + " kalah)"));
        return true;
    }
}
