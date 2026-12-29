package com.reconnaissance.factions;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.entity.Item;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.ItemDespawnEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.InventoryHolder;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

final class FactionListener implements Listener {
    private final ReconnaissanceFactionsPlugin plugin;
    private final FactionManager manager;
    private final Map<UUID, UUID> lastTerritory = new HashMap<>();

    FactionListener(ReconnaissanceFactionsPlugin plugin, FactionManager manager) {
        this.plugin = plugin;
        this.manager = manager;
    }

    @EventHandler
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        Faction faction = manager.byPlayer(player.getUniqueId());
        Component prefix = faction != null && faction.official && !isInvisible(player)
            ? Component.text("[" + faction.name + "] ", manager.color(faction))
            : Component.empty();
        String displayName = isInvisible(player) ? scrambledName(player) : player.getName();
        event.renderer((source, sourceDisplayName, message, viewer) ->
            prefix.append(Component.text(displayName, NamedTextColor.WHITE))
                .append(Component.text(": ", NamedTextColor.WHITE))
                .append(Component.text(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(message), NamedTextColor.WHITE)));
    }
    @EventHandler
    @EventHandler
    public void onPotionEffectChange(org.bukkit.event.entity.EntityPotionEffectEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        if (event.getModifiedType() != org.bukkit.potion.PotionEffectType.INVISIBILITY) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            plugin.updateFactionNameTag(player);
            plugin.updatePlayerList(player);
        });
    }

    public void onJoin(PlayerJoinEvent event) {
        plugin.updatePlayerList(event.getPlayer());
        plugin.updateFactionNameTag(event.getPlayer());
        manager.deliverPendingMace(event.getPlayer());
        announceTerritory(event.getPlayer(), event.getPlayer().getLocation());
        manager.syncTopMaces();
    }

    @EventHandler
    public void onMaceHolderQuit(PlayerQuitEvent event) {
        // Persist the actual holder before any later leaderboard sync can issue a mace.
        manager.recordMaceHolder(event.getPlayer());
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        if (event.getTo() == null) return;
        if (event.getFrom().getBlockX() == event.getTo().getBlockX()
            && event.getFrom().getBlockZ() == event.getTo().getBlockZ()) return;
        announceTerritory(event.getPlayer(), event.getTo());
    }

    private void announceTerritory(Player player, Location location) {
        Faction faction = manager.claimAt(location);
        UUID current = faction == null ? null : faction.id;
        UUID previous = lastTerritory.put(player.getUniqueId(), current);
        if (current != null && !current.equals(previous)) {
            player.sendTitle(ChatColor.GOLD + "ENTERED TERRITORY",
                ChatColor.WHITE + faction.name, 10, 45, 10);
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        Player victim = event.getEntity();
        Player killer = victim.getKiller();

        // Hide real names in the public death message whenever either player is invisible.
        Component deathMessage = event.deathMessage();
        if (deathMessage != null) {
            String text = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(deathMessage);
            // The player who dies is always identified by their real username.
            // Only disguise an invisible killer in the death message.
            if (killer != null && isInvisible(killer)) text = text.replace(killer.getName(), scrambledName(killer));
            event.deathMessage(Component.text(text));
        }

        if (killer == null) return;
        int before = manager.byPlayer(killer.getUniqueId()) == null ? -1 : manager.byPlayer(killer.getUniqueId()).points;
        manager.awardKill(killer, victim);
        plugin.refreshAllPlayerLists();
        Faction faction = manager.byPlayer(killer.getUniqueId());
        if (faction != null && faction.official && faction.points > before) {
            killer.sendMessage(ChatColor.GREEN + "+" + (faction.points - before)
                + " faction points. Your faction now has " + faction.points + " points.");
        }
    }

    private boolean isInvisible(Player player) {
        return player.hasPotionEffect(org.bukkit.potion.PotionEffectType.INVISIBILITY);
    }

    private String scrambledName(Player player) {
        // A stable alias derived from the player's UUID, not their real username.
        String alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        long seed = player.getUniqueId().getMostSignificantBits() ^ player.getUniqueId().getLeastSignificantBits();
        StringBuilder alias = new StringBuilder("???");
        for (int i = 0; i < 5; i++) {
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            int index = (int) Math.floorMod(seed >>> 16, alphabet.length());
            alias.append(alphabet.charAt(index));
        }
        return alias.toString();
    }


    @EventHandler(priority = org.bukkit.event.EventPriority.HIGHEST)
    public void onFactionMaceHit(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player attacker)) return;
        ItemStack weapon = attacker.getInventory().getItemInMainHand();
        if (!manager.isFactionMace(weapon)) return;
        if (attacker.hasCooldown(Material.MACE)) {
            event.setCancelled(true);
            return;
        }
        attacker.setCooldown(Material.MACE, 45 * 20);
    }

    @EventHandler
    public void onFactionMaceDeathDrop(PlayerDeathEvent event) {
        event.getDrops().removeIf(item -> {
            if (!manager.isFactionMace(item)) return false;
            Faction faction = managerFaction(manager.maceFactionId(item));
            if (faction != null) manager.returnMaceToOwner(faction, item);
            return true;
        });
    }

    @EventHandler
    public void onFactionMaceDestroyed(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Item dropped)) return;
        ItemStack stack = dropped.getItemStack();
        if (!manager.isFactionMace(stack)) return;
        Faction faction = managerFaction(manager.maceFactionId(stack));
        if (faction == null) return;
        event.setCancelled(true);
        dropped.remove();
        manager.returnMaceToOwner(faction, stack);
    }

    @EventHandler
    public void onFactionMaceDespawn(ItemDespawnEvent event) {
        ItemStack stack = event.getEntity().getItemStack();
        if (!manager.isFactionMace(stack)) return;
        Faction faction = managerFaction(manager.maceFactionId(stack));
        if (faction == null) return;
        event.setCancelled(true);
        event.getEntity().remove();
        manager.returnMaceToOwner(faction, stack);
    }

    private Faction managerFaction(UUID factionId) {
        if (factionId == null) return null;
        for (Faction faction : manager.all()) if (faction.id.equals(factionId)) return faction;
        return null;
    }

    @EventHandler
    public void onMacePickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        ItemStack item = event.getItem().getItemStack();
        if (!manager.isFactionMace(item)) return;
        UUID factionId = manager.maceFactionId(item);
        Faction faction = null;
        for (Faction candidate : manager.all()) if (candidate.id.equals(factionId)) faction = candidate;
        if (faction == null || !manager.isTopThreeFaction(factionId) || !faction.members.contains(player.getUniqueId())) {
            event.setCancelled(true);
            if (faction != null && manager.isTopThreeFaction(factionId)) manager.returnMaceToOwner(faction, item);
            event.getItem().remove();
            player.sendMessage(ChatColor.RED + "That mace is not available to your faction.");
        }
    }

    @EventHandler
    public void onMaceInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        ItemStack current = event.getCurrentItem();
        ItemStack cursor = event.getCursor();
        ItemStack restricted = manager.isFactionMace(current) ? current : manager.isFactionMace(cursor) ? cursor : null;
        if (restricted == null) return;
        boolean externalStorage = event.getClickedInventory() != null
            && event.getClickedInventory() != player.getInventory();
        boolean shiftTransfer = event.isShiftClick() && manager.isFactionMace(current);
        boolean hotbarTransfer = event.getHotbarButton() >= 0
            && manager.isFactionMace(player.getInventory().getItem(event.getHotbarButton()));
        if (externalStorage || shiftTransfer || hotbarTransfer) {
            event.setCancelled(true);
            player.sendMessage(ChatColor.RED + "Faction maces cannot be stored or transferred into containers.");
            return;
        }
        UUID factionId = manager.maceFactionId(restricted);
        Faction faction = null;
        for (Faction candidate : manager.all()) if (candidate.id.equals(factionId)) faction = candidate;
        if (faction == null || !manager.isTopThreeFaction(factionId) || !faction.members.contains(player.getUniqueId())) {
            event.setCancelled(true);
            if (current != null && manager.isFactionMace(current)) event.setCurrentItem(null);
            if (cursor != null && manager.isFactionMace(cursor)) player.setItemOnCursor(null);
            if (faction != null && manager.isTopThreeFaction(factionId)) manager.returnMaceToOwner(faction, restricted);
            player.sendMessage(ChatColor.RED + "Only current top-three faction members can hold that mace.");
        }
    }

    @EventHandler
    public void onMaceInventoryDrag(InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        ItemStack oldCursor = event.getOldCursor();
        if (!manager.isFactionMace(oldCursor)) return;
        if (event.getRawSlots().stream().anyMatch(slot -> slot < event.getView().getTopInventory().getSize())) {
            event.setCancelled(true);
            player.sendMessage(ChatColor.RED + "Faction maces cannot be stored in containers.");
            return;
        }
        UUID factionId = manager.maceFactionId(oldCursor);
        Faction faction = null;
        for (Faction candidate : manager.all()) if (candidate.id.equals(factionId)) faction = candidate;
        if (faction == null || !manager.isTopThreeFaction(factionId) || !faction.members.contains(player.getUniqueId())) {
            event.setCancelled(true);
            player.setItemOnCursor(null);
            if (faction != null && manager.isTopThreeFaction(factionId)) manager.returnMaceToOwner(faction, oldCursor);
            player.sendMessage(ChatColor.RED + "Only current top-three faction members can hold that mace.");
        }
    }

    @EventHandler
    public void onPrepareMaceCraft(org.bukkit.event.inventory.PrepareItemCraftEvent event) {
        ItemStack result = event.getInventory().getResult();
        if (result != null && result.getType() == Material.MACE) {
            event.getInventory().setResult(new ItemStack(Material.AIR));
        }
    }

    @EventHandler
    public void onMaceCraft(org.bukkit.event.inventory.CraftItemEvent event) {
        ItemStack result = event.getCurrentItem();
        if (result != null && result.getType() == Material.MACE) {
            event.setCancelled(true);
            if (event.getWhoClicked() instanceof Player player) {
                player.sendMessage(ChatColor.RED + "Maces cannot be crafted on this server.");
            }
        }
    }

    @EventHandler
    public void onMaceHopperMove(org.bukkit.event.inventory.InventoryMoveItemEvent event) {
        if (manager.isFactionMace(event.getItem())) event.setCancelled(true);
    }

    @EventHandler
    public void onMaceHopperPickup(org.bukkit.event.inventory.InventoryPickupItemEvent event) {
        if (manager.isFactionMace(event.getItem().getItemStack())) event.setCancelled(true);
    }

    @EventHandler
    public void onMaceItemFrame(PlayerInteractEntityEvent event) {
        if (event.getRightClicked() instanceof org.bukkit.entity.ItemFrame
            && manager.isFactionMace(event.getPlayer().getInventory().getItem(event.getHand()))) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(ChatColor.RED + "Faction maces cannot be placed in item frames.");
        }
    }

    @EventHandler
    public void onMaceArmorStand(org.bukkit.event.player.PlayerArmorStandManipulateEvent event) {
        if (manager.isFactionMace(event.getPlayerItem())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(ChatColor.RED + "Faction maces cannot be equipped on armour stands.");
        }
    }

    @EventHandler
    public void onBorderPhysics(BlockPhysicsEvent event) {
        if (manager.isBorderBlock(event.getBlock().getLocation())) event.setCancelled(true);
    }

    @EventHandler
    public void onBorderPistonExtend(BlockPistonExtendEvent event) {
        if (event.getBlocks().stream().anyMatch(block -> manager.isBorderBlock(block.getLocation()))) event.setCancelled(true);
    }

    @EventHandler
    public void onBorderPistonRetract(BlockPistonRetractEvent event) {
        if (event.getBlocks().stream().anyMatch(block -> manager.isBorderBlock(block.getLocation()))) event.setCancelled(true);
    }

    @EventHandler
    public void onBlockBreak(BlockBreakEvent event) {
        Faction claim = manager.claimAt(event.getBlock().getLocation());
        if (claim == null) return;
        if (manager.isBorderBlock(event.getBlock().getLocation())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(ChatColor.RED + "Faction gold borders cannot be broken.");
            return;
        }
        if (!manager.isMember(claim, event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(ChatColor.RED + "You cannot break blocks in " + claim.name + "'s territory.");
        }
    }

    @EventHandler
    public void onBlockPlace(BlockPlaceEvent event) {
        if (manager.isBorderBlock(event.getBlockPlaced().getLocation())) {
            event.setCancelled(true);
            return;
        }
        Faction claim = manager.claimAt(event.getBlock().getLocation());
        if (claim == null) return;
        Material type = event.getBlockPlaced().getType();
        boolean rail = type.name().equals("RAIL") || type.name().endsWith("_RAIL");
        if (!manager.isMember(claim, event.getPlayer().getUniqueId()) && type != Material.COBWEB && !rail) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(ChatColor.RED + "Enemies may only place cobwebs and water here.");
        }
    }

    private boolean isExplosive(Material material) {
        String name = material.name();
        return material == Material.TNT || material == Material.END_CRYSTAL ||
            material == Material.RESPAWN_ANCHOR || name.endsWith("_BED");
    }

    @EventHandler
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        Faction claim = manager.claimAt(event.getBlock().getLocation());
        if (claim == null) return;
        if (event.getBucket() == Material.LAVA_BUCKET) {
            if (!manager.isMember(claim, event.getPlayer().getUniqueId())) {
                event.setCancelled(true);
                event.getPlayer().sendMessage(ChatColor.RED + "Enemies cannot place lava in faction territory.");
            }
            return;
        }
        if (!manager.isMember(claim, event.getPlayer().getUniqueId()) && event.getBucket() != Material.WATER_BUCKET) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(ChatColor.RED + "Enemies may only place water here.");
        }
    }

    @EventHandler
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        Location location = event.getInventory().getLocation();
        if (location == null || !(location.getBlock().getState() instanceof InventoryHolder)) return;
        Faction claim = manager.claimAt(location);
        if (claim != null && !manager.isMember(claim, player.getUniqueId())) {
            event.setCancelled(true);
            player.sendMessage(ChatColor.RED + "You cannot open containers in " + claim.name + "'s territory.");
        }
    }

    @EventHandler
    public void onIgnite(BlockIgniteEvent event) {
        if (manager.claimAt(event.getBlock().getLocation()) == null) return;
        // Flint and steel may create a fire block inside claims. Fire is still
        // prevented from spreading (onSpread) or consuming blocks (onBurn).
        if (event.getCause() != BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onBurn(BlockBurnEvent event) {
        if (manager.claimAt(event.getBlock().getLocation()) != null) event.setCancelled(true);
    }

    @EventHandler
    public void onSpread(BlockSpreadEvent event) {
        // Allow natural block spreading inside faction claims (grass, mycelium,
        // bamboo-related spread, etc.). Fire remains disabled in claims.
        if (event.getNewState().getType() == Material.FIRE
            && manager.claimAt(event.getBlock().getLocation()) != null) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.HIGHEST)
    public void onEntityExplosion(EntityExplodeEvent event) {
        // Preserve vanilla entity damage and knockback. Only suppress terrain
        // destruction when the explosion originates in faction territory.
        if (manager.claimAt(event.getLocation()) != null) {
            event.blockList().clear();
            return;
        }
        event.blockList().removeIf(block -> manager.claimAt(block.getLocation()) != null);
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.HIGHEST)
    public void onBlockExplosion(BlockExplodeEvent event) {
        // Bed/anchor explosions are block-origin explosions. Keep their player
        // damage and knockback, but prevent all block destruction in claims.
        if (manager.claimAt(event.getBlock().getLocation()) != null) {
            event.blockList().clear();
            return;
        }
        event.blockList().removeIf(block -> manager.claimAt(block.getLocation()) != null);
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        if (event.getClickedBlock() == null) return;
        Faction claim = manager.claimAt(event.getClickedBlock().getLocation());
        if (claim == null) return;
    }
}
