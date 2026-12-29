package com.reconnaissance.factions;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;
import org.bukkit.scoreboard.Team.Option;
import org.bukkit.scoreboard.Team.OptionStatus;

public final class ReconnaissanceFactionsPlugin extends JavaPlugin {
    private FactionManager factions;
    private TeleportCombatController teleports;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        factions = new FactionManager(this);
        FactionCommand commands = new FactionCommand(this, factions);
        for (String name : new String[]{"team", "faction", "expand", "warp", "mace", "ally", "allay", "point", "cobweb", "sponge", "leave"}) {
            if (getCommand(name) != null) {
                getCommand(name).setExecutor(commands);
                getCommand(name).setTabCompleter(commands);
            }
        }
        getServer().getPluginManager().registerEvents(new FactionListener(this, factions), this);
        teleports = new TeleportCombatController(this, factions);
        getServer().getPluginManager().registerEvents(teleports, this);
        refreshAllPlayerLists();
        factions.syncTopMaces();
        refreshLocatorBar();
        Bukkit.getScheduler().runTaskTimer(this, this::refreshLocatorBar, 20L, 20L);
        getLogger().info("Reconnaissance Factions enabled. Loaded " + factions.all().size() + " teams/factions.");
    }

    @Override
    public void onDisable() {
        if (factions != null) factions.save();
    }

    // Only members of the current #1 official faction transmit locator-bar waypoints.
    // Everyone's receive range is left untouched, so all players can see the #1 faction.
    private void refreshLocatorBar() {
        if (factions == null) return;
        Faction topFaction = factions.leaderboard().stream().findFirst().orElse(null);
        for (Player player : Bukkit.getOnlinePlayers()) {
            AttributeInstance transmitRange = player.getAttribute(Attribute.WAYPOINT_TRANSMIT_RANGE);
            if (transmitRange == null) continue;
            boolean allowedDimension = player.getWorld().getEnvironment() == org.bukkit.World.Environment.NETHER
                || player.getWorld().getEnvironment() == org.bukkit.World.Environment.THE_END;
            boolean isTopFactionMember = topFaction != null && topFaction.members.contains(player.getUniqueId());
            double desiredRange = allowedDimension && isTopFactionMember ? transmitRange.getDefaultValue() : 0.0;
            if (Double.compare(transmitRange.getBaseValue(), desiredRange) != 0) {
                transmitRange.setBaseValue(desiredRange);
            }
        }
    }

    void startTeleport(Player player, org.bukkit.Location destination) {
        teleports.startTeleport(player, destination);
    }

    void refreshAllPlayerLists() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            updatePlayerList(player);
            updateFactionNameTag(player);
        }
    }

    void updateFactionNameTag(Player player) {
        Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
        String teamName = "rf" + player.getUniqueId().toString().replace("-", "").substring(0, 14);
        Team old = board.getTeam(teamName);
        if (old != null) old.unregister();
        Faction faction = factions.byPlayer(player.getUniqueId());
        if (faction == null || !faction.official) return;
        Team team = board.registerNewTeam(teamName);
        boolean invisible = player.hasPotionEffect(org.bukkit.potion.PotionEffectType.INVISIBILITY);
        team.prefix(invisible ? Component.empty() : Component.text(faction.name + " ", factions.color(faction)));
        team.setOption(Option.NAME_TAG_VISIBILITY, OptionStatus.ALWAYS);
        team.addEntry(player.getName());
    }

    void refreshFactionNameTags() {
        for (Player player : Bukkit.getOnlinePlayers()) updateFactionNameTag(player);
    }

    void updatePlayerList(Player player) {
        player.setPlayerListHeader(ChatColor.GOLD.toString() + ChatColor.BOLD + "RECONNAISSANCE SMP");
        player.setPlayerListFooter("");
        Faction faction = factions.byPlayer(player.getUniqueId());
        if (faction != null && faction.official) {
            Component listName = (player.hasPotionEffect(org.bukkit.potion.PotionEffectType.INVISIBILITY)
                    ? Component.empty()
                    : Component.text("[" + faction.name + "] ", factions.color(faction)))
                .append(Component.text(player.getName(), NamedTextColor.WHITE));
            player.playerListName(listName);
        } else {
            player.playerListName(Component.text(player.getName(), NamedTextColor.WHITE));
        }
    }
}
