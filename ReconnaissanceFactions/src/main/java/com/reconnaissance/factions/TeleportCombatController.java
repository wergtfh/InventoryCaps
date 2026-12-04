package com.reconnaissance.factions;

import org.bukkit.Bukkit;
import net.kyori.adventure.text.Component;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

final class TeleportCombatController implements Listener {
    private final ReconnaissanceFactionsPlugin plugin;
    private final FactionManager factions;
    private final Map<UUID, Long> combatUntil = new HashMap<>();
    private final Map<UUID, BukkitRunnable> teleports = new HashMap<>();
    private final Map<UUID, Location> teleportOrigins = new HashMap<>();
    private final Map<UUID, Long> lastTenSecondWarning = new HashMap<>();
    private final java.util.Set<UUID> combatLoggedOut = new java.util.HashSet<>();

    TeleportCombatController(ReconnaissanceFactionsPlugin plugin, FactionManager factions) {
        this.plugin = plugin;
        this.factions = factions;
        new BukkitRunnable() {
            @Override public void run() {
                long now = System.currentTimeMillis();
                for (UUID id : Map.copyOf(combatUntil).keySet()) {
                    Player player = Bukkit.getPlayer(id);
                    long left = combatUntil.getOrDefault(id, 0L) - now;
                    if (left <= 0) {
                        combatUntil.remove(id);
                        lastTenSecondWarning.remove(id);
                        if (player != null) {
                            player.sendActionBar(Component.text("You are no longer in combat."));
                            player.sendMessage(ChatColor.GREEN + "You are no longer in combat.");
                        }
                    } else if (player != null) {
                        long secondsLeft = (left + 999L) / 1000L;
                        player.sendActionBar(Component.text("IN COMBAT  •  " + secondsLeft + "s"));
                        if (secondsLeft == 10 && lastTenSecondWarning.getOrDefault(id, 0L) != combatUntil.get(id)) {
                            lastTenSecondWarning.put(id, combatUntil.get(id));
                            player.sendMessage(ChatColor.YELLOW + "Combat ends in 10 seconds!");
                        }
                    }
                }
            }
        }.runTaskTimer(plugin, 20L, 20L);
    }

    boolean isInCombat(Player player) {
        return combatUntil.getOrDefault(player.getUniqueId(), 0L) > System.currentTimeMillis();
    }

    void startTeleport(Player player, Location destination) {
        if (isInCombat(player)) {
            player.sendMessage(ChatColor.RED + "You cannot teleport while in combat!");
            return;
        }
        cancelTeleport(player, null);
        Location origin = player.getLocation().clone();
        teleportOrigins.put(player.getUniqueId(), origin);
        player.sendMessage(ChatColor.YELLOW + "Teleporting in 10 seconds. Don't move or take damage.");
        BukkitRunnable task = new BukkitRunnable() {
            int seconds = 9;
            @Override public void run() {
                if (!player.isOnline()) { cancelTeleport(player, null); cancel(); return; }
                if (isInCombat(player)) { cancelTeleport(player, "Teleport cancelled because you entered combat."); cancel(); return; }
                Location current = player.getLocation();
                // Yaw and pitch are deliberately ignored: looking around is not movement.
                double dx = current.getX() - origin.getX();
                double dy = current.getY() - origin.getY();
                double dz = current.getZ() - origin.getZ();
                if ((dx * dx + dy * dy + dz * dz) > 0.0001) {
                    cancelTeleport(player, "Teleport cancelled because you moved.");
                    cancel();
                    return;
                }
                player.sendActionBar(Component.text("Teleporting in " + Math.max(0, seconds) + "s"));
                if (seconds <= 0) {
                    Location safe = factions.warpLocationAt(destination);
                    if (safe == null) player.sendMessage(ChatColor.RED + "Teleport cancelled: the destination is unsafe.");
                    else player.teleport(safe);
                    player.sendActionBar(Component.empty());
                    teleports.remove(player.getUniqueId());
                    teleportOrigins.remove(player.getUniqueId());
                    cancel();
                    return;
                }
                if (seconds <= 5) player.sendMessage(ChatColor.YELLOW + "Teleporting in " + seconds + "...");
                seconds--;
            }
        };
        teleports.put(player.getUniqueId(), task);
        task.runTaskTimer(plugin, 20L, 20L);
    }

    void cancelTeleport(Player player, String message) {
        BukkitRunnable task = teleports.remove(player.getUniqueId());
        if (task != null) task.cancel();
        teleportOrigins.remove(player.getUniqueId());
        if (message != null && task != null) {
            player.sendMessage(ChatColor.RED + message);
            player.sendActionBar(Component.empty());
        }
    }

    @EventHandler
    public void onJoin(org.bukkit.event.player.PlayerJoinEvent event) {
        if (combatLoggedOut.remove(event.getPlayer().getUniqueId())) {
            event.getPlayer().sendMessage(ChatColor.RED + "You logged out during combat and were killed!");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && teleports.containsKey(player.getUniqueId())) {
            cancelTeleport(player, "Teleport cancelled because you took damage.");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerCombat(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) return;
        Player attacker = null;
        if (event.getDamager() instanceof Player p) attacker = p;
        else if (event.getDamager() instanceof Projectile projectile && projectile.getShooter() instanceof Player p) attacker = p;
        if (attacker == null || attacker.equals(victim)) return;
        Faction a = factions.byPlayer(attacker.getUniqueId());
        Faction v = factions.byPlayer(victim.getUniqueId());
        if (a != null && v != null && a.id.equals(v.id)) return;
        tag(attacker);
        tag(victim);
    }

    private void tag(Player player) {
        boolean already = isInCombat(player);
        combatUntil.put(player.getUniqueId(), System.currentTimeMillis() + 60_000L);
        if (teleports.containsKey(player.getUniqueId())) {
            cancelTeleport(player, "Teleport cancelled because you entered combat.");
        }
        if (!already) {
            player.sendMessage(ChatColor.RED + "You are now in combat for 60 seconds!");
        }
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        if (teleports.containsKey(event.getPlayer().getUniqueId()) && event.getTo() != null
            && (Math.abs(event.getFrom().getX() - event.getTo().getX()) > 0.0001
            || Math.abs(event.getFrom().getY() - event.getTo().getY()) > 0.0001
            || Math.abs(event.getFrom().getZ() - event.getTo().getZ()) > 0.0001)) {
            cancelTeleport(event.getPlayer(), "Teleport cancelled because you moved.");
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        UUID id = event.getEntity().getUniqueId();
        combatUntil.remove(id);
        lastTenSecondWarning.remove(id);
        event.getEntity().sendActionBar(Component.empty());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        cancelTeleport(player, null);
        if (isInCombat(player)) {
            combatUntil.remove(player.getUniqueId());
            combatLoggedOut.add(player.getUniqueId());
            player.setHealth(0.0);
            Bukkit.broadcastMessage(ChatColor.RED + player.getName() + " logged out during combat and was killed!");
        }
    }
}
