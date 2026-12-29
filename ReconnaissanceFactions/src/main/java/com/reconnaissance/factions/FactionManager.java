package com.reconnaissance.factions;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.Material;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

final class FactionManager {
    private static final String TEST_TEAM_NAME = "mkdiaeruf";
    private final JavaPlugin plugin;
    private final Map<UUID, Faction> factions = new LinkedHashMap<>();
    private final Map<UUID, UUID> pendingInvites = new HashMap<>();
    private final Map<UUID, Set<UUID>> disbandVotes = new HashMap<>();
    private final Map<UUID, ItemStack> pendingMaceReturns = new HashMap<>();
    private final File file;
    private final NamespacedKey maceFactionKey;

    FactionManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.maceFactionKey = new NamespacedKey(plugin, "faction_mace");
        this.file = new File(plugin.getDataFolder(), "factions.yml");
        load();
    }

    Collection<Faction> all() { return Collections.unmodifiableCollection(factions.values()); }
    int adjustPoints(Faction faction, int delta) {
        faction.points = Math.max(0, faction.points + delta);
        save();
        return faction.points;
    }

    Faction byPlayer(UUID player) {
        for (Faction faction : factions.values()) if (faction.members.contains(player)) return faction;
        return null;
    }
    Faction byName(String name) {
        for (Faction faction : factions.values()) if (faction.name.equalsIgnoreCase(name)) return faction;
        return null;
    }
    boolean isLeader(Player player, Faction faction) { return faction != null && faction.owner.equals(player.getUniqueId()); }
    boolean isMember(Faction faction, UUID player) {
        if (faction == null) return false;
        if (faction.members.contains(player)) return true;
        Faction playersFaction = byPlayer(player);
        return playersFaction != null && faction.allies.contains(playersFaction.id)
            && playersFaction.allies.contains(faction.id);
    }

    String disbandAlliance(Player player, String targetName) {
        Faction own = byPlayer(player.getUniqueId());
        if (own == null || !own.official) return "You must belong to an official faction.";
        if (!isLeader(player, own)) return "Only your faction leader can manage alliances.";
        Faction target = byName(targetName);
        if (target == null || !target.official) return "Faction not found.";
        if (target.id.equals(own.id)) return "You cannot disband an alliance with your own faction.";
        boolean removed = own.allies.remove(target.id);
        removed |= target.allies.remove(own.id);
        own.allianceRequests.remove(target.id);
        target.allianceRequests.remove(own.id);
        if (!removed) return "Your faction is not allied with " + target.name + ".";
        save();
        Player targetLeader = Bukkit.getPlayer(target.owner);
        if (targetLeader != null) targetLeader.sendMessage(ChatColor.RED + "Your alliance with " + own.name + " has been disbanded.");
        return "Alliance with " + target.name + " has been disbanded.";
    }

    String acceptAlliance(Player player) {
        Faction own = byPlayer(player.getUniqueId());
        if (own == null || !own.official) return "You must belong to an official faction to accept an alliance.";
        if (!isLeader(player, own)) return "Only your faction leader can accept alliance requests.";
        List<Faction> requests = own.allianceRequests.stream().map(factions::get)
            .filter(Objects::nonNull).filter(f -> f.official).toList();
        if (requests.isEmpty()) return "Your faction has no pending alliance requests.";
        if (requests.size() > 1) {
            String names = requests.stream().map(f -> f.name).sorted(String.CASE_INSENSITIVE_ORDER)
                .collect(Collectors.joining(", "));
            return "You have multiple alliance requests: " + names + ". Use /ally <faction> to accept a specific one.";
        }
        Faction target = requests.get(0);
        own.allianceRequests.remove(target.id);
        own.allies.add(target.id);
        target.allies.add(own.id);
        target.allianceRequests.remove(own.id);
        save();
        Player targetLeader = Bukkit.getPlayer(target.owner);
        if (targetLeader != null) targetLeader.sendMessage(ChatColor.GREEN + own.name + " accepted your alliance request.");
        return "Alliance accepted! Your faction is now allied with " + target.name + ".";
    }

    String ally(Player player, String targetName) {
        Faction own = byPlayer(player.getUniqueId());
        if (own == null || !own.official) return "You must belong to an official faction to form alliances.";
        if (!isLeader(player, own)) return "Only your faction leader can manage alliances.";
        Faction target = byName(targetName);
        if (target == null || !target.official) return "Faction not found.";
        if (target.id.equals(own.id)) return "You cannot ally with your own faction.";
        if (own.allies.contains(target.id)) {
            own.allies.remove(target.id);
            target.allies.remove(own.id);
            own.allianceRequests.remove(target.id);
            target.allianceRequests.remove(own.id);
            save();
            return "Alliance with " + target.name + " has been ended.";
        }
        if (own.allianceRequests.remove(target.id)) {
            own.allies.add(target.id);
            target.allies.add(own.id);
            target.allianceRequests.remove(own.id);
            save();
            Player targetLeader = Bukkit.getPlayer(target.owner);
            if (targetLeader != null) targetLeader.sendMessage(ChatColor.GREEN + "Your faction's alliance with " + own.name + " was accepted.");
            return "Alliance formed with " + target.name + "! Both factions now share territory permissions.";
        }
        target.allianceRequests.add(own.id);
        save();
        Player targetLeader = Bukkit.getPlayer(target.owner);
        if (targetLeader != null) targetLeader.sendMessage(ChatColor.GOLD + own.name + " has requested an alliance. Accept with /ally " + own.name + ".");
        return "Alliance request sent to " + target.name + "'s leader. They can accept with /ally " + own.name + ".";
    }

    String createTeam(Player player, String name) {
        if (byPlayer(player.getUniqueId()) != null) return "You are already in a team.";
        if (name == null || !name.matches("[A-Za-z]{1,10}")) return "Team names must contain 1-10 letters only.";
        if (byName(name) != null) return "That team name is already taken.";
        Faction faction = new Faction(UUID.randomUUID(), name, player.getUniqueId());
        if (name.equalsIgnoreCase(TEST_TEAM_NAME)) {
            faction.points = 100;
            faction.expansionChunks = 100;
        }
        factions.put(faction.id, faction);
        save();
        return "Team " + name + " created. Invite players with /team invite <player>.";
    }

    String invite(Player inviter, Player target) {
        Faction faction = byPlayer(inviter.getUniqueId());
        if (faction == null) return "You are not in a team.";
        if (!isLeader(inviter, faction)) return "Only the team leader can invite players.";
        if (byPlayer(target.getUniqueId()) != null) return target.getName() + " is already in a team.";
        if (faction.members.contains(target.getUniqueId())) return "That player is already in your team.";
        pendingInvites.put(target.getUniqueId(), faction.id);
        save();
        target.sendMessage(Component.text("You have been invited to " + faction.name + ". Type /team accept to join.", NamedTextColor.GREEN));
        return "Invite sent to " + target.getName() + ".";
    }

    String accept(Player player) {
        UUID factionId = pendingInvites.remove(player.getUniqueId());
        if (factionId == null) return "You do not have a pending team invite.";
        Faction faction = factions.get(factionId);
        if (faction == null) return "That team no longer exists.";
        if (byPlayer(player.getUniqueId()) != null) return "Leave your current team before accepting another invite.";
        faction.members.add(player.getUniqueId());
        save();
        return "You joined " + faction.name + ".";
    }


    String kickTeamMember(Player leader, String targetName) {
        Faction faction = byPlayer(leader.getUniqueId());
        if (faction == null) return "You are not in a team.";
        if (!isLeader(leader, faction)) return "Only the faction leader can kick teammates.";
        if (targetName == null || targetName.isBlank()) return "Usage: /team kick <player>";
        UUID targetId = null;
        String actualName = null;
        for (UUID memberId : faction.members) {
            String memberName = Bukkit.getOfflinePlayer(memberId).getName();
            if (memberName != null && memberName.equalsIgnoreCase(targetName)) {
                targetId = memberId;
                actualName = memberName;
                break;
            }
        }
        if (targetId == null) return "That player is not in your team.";
        if (targetId.equals(faction.owner)) return "You cannot kick the faction leader.";
        faction.members.remove(targetId);
        faction.lastVictims.remove(targetId);
        save();
        Player target = Bukkit.getPlayer(targetId);
        if (target != null) target.sendMessage(ChatColor.RED + "You have been kicked from " + faction.name + ".");
        syncTopMaces();
        return "Kicked " + actualName + " from " + faction.name + ".";
    }

    String leaveTeam(Player player) {
        Faction faction = byPlayer(player.getUniqueId());
        if (faction == null) return "You are not in a team.";
        if (isLeader(player, faction)) return "The team leader cannot leave. Use /team delete to disband the team.";
        faction.members.remove(player.getUniqueId());
        faction.lastVictims.remove(player.getUniqueId());
        save();
        syncTopMaces();
        return "You left " + faction.name + ".";
    }

    String startDisband(Player player) {
        Faction faction = byPlayer(player.getUniqueId());
        if (faction == null) return "You are not in a team.";
        if (!isLeader(player, faction)) return "Only the team leader can start a disband vote.";
        if (!faction.official) {
            removeFaction(faction);
            return "Team " + faction.name + " has been disbanded.";
        }
        Set<UUID> votes = disbandVotes.computeIfAbsent(faction.id, ignored -> new HashSet<>());
        votes.add(player.getUniqueId());
        int requiredVotes = (int) Math.ceil(faction.members.size() * 0.90);
        if (votes.size() >= requiredVotes) {
            String name = faction.name;
            removeFaction(faction);
            return "Faction " + name + " has been disbanded. Its claim, border and all points have been removed.";
        }
        return "Disband vote started. Your vote counts. " + votes.size() + "/" + requiredVotes + " yes votes (90% required). Members use /team delete confirm.";
    }

    String confirmDisband(Player player) {
        Faction faction = byPlayer(player.getUniqueId());
        if (faction == null) return "You are not in a team.";
        if (!faction.official) return "This team does not need a vote. Ask its leader to use /team delete.";
        Set<UUID> votes = disbandVotes.get(faction.id);
        if (votes == null) return "There is no active disband vote. Ask the team leader to use /team delete.";
        if (!votes.add(player.getUniqueId())) return "Your vote has already been counted.";
        int requiredVotes = (int) Math.ceil(faction.members.size() * 0.90);
        if (votes.size() >= requiredVotes) {
            String name = faction.name;
            removeFaction(faction);
            return "Faction " + name + " has been disbanded. Its claim, border and all points have been removed.";
        }
        return "Disband vote recorded: " + votes.size() + "/" + requiredVotes + " yes votes (90% required).";
    }

    private void removeFaction(Faction faction) {
        restoreBorders(faction);
        disbandVotes.remove(faction.id);
        factions.remove(faction.id);
        for (Faction other : factions.values()) {
            other.allies.remove(faction.id);
            other.allianceRequests.remove(faction.id);
        }
        pendingInvites.values().removeIf(id -> id.equals(faction.id));
        for (Player online : Bukkit.getOnlinePlayers()) {
            for (int slot = 0; slot < online.getInventory().getSize(); slot++) {
                if (faction.id.equals(maceFactionId(online.getInventory().getItem(slot))))
                    online.getInventory().setItem(slot, null);
            }
        }
        save();
        syncTopMaces();
    }

    String createClaim(Player player) {
        Faction faction = byPlayer(player.getUniqueId());
        if (faction == null) return "Create a team first with /team create <name>.";
        if (!isLeader(player, faction)) return "Only the team leader can create the faction claim.";
        if (faction.official) return "Your faction already has a claim.";
        boolean testFaction = faction.name.equalsIgnoreCase(TEST_TEAM_NAME);
        if (!testFaction && faction.members.size() < 4) return "You need at least 4 team members to create a faction.";
        if (testFaction) {
            faction.points = Math.max(faction.points, 100);
            faction.expansionChunks = Math.max(faction.expansionChunks, 100);
        }
        World world = player.getWorld();
        int cx = player.getLocation().getChunk().getX();
        int cz = player.getLocation().getChunk().getZ();
        Set<ChunkKey> initial = new LinkedHashSet<>();
        for (int x = cx - 3; x <= cx + 4; x++) {
            for (int z = cz - 3; z <= cz + 4; z++) {
                ChunkKey key = new ChunkKey(x, z);
                if (isChunkUnavailable(world, key, faction)) return "Claim cancelled: another claim or spawn protection is in the way.";
                initial.add(key);
            }
        }
        faction.worldId = world.getUID();
        faction.chunks.addAll(initial);
        faction.official = true;
        setInitialWarpAtClaimCenter(faction, world, cx, cz);
        rebuildBorders(faction);
        save();
        syncTopMaces();
        return "Faction " + faction.name + " created with an 8x8 chunk claim." + (testFaction ? " Test mode: 5-member requirement bypassed, 100 points and 100 expansion chunks granted." : "");
    }

    private void setInitialWarpAtClaimCenter(Faction faction, World world, int centerChunkX, int centerChunkZ) {
        // The initial claim spans centerChunk-3 through centerChunk+4 on both axes.
        // Its geometric centre is therefore at the boundary coordinate +1 chunk from the origin.
        double x = ((centerChunkX + 1) << 4);
        double z = ((centerChunkZ + 1) << 4);
        int blockX = (int) Math.floor(x);
        int blockZ = (int) Math.floor(z);
        int y = findTerrainSurfaceY(world, blockX, blockZ) + 1;
        faction.warpWorldId = world.getUID();
        faction.warpX = x;
        faction.warpY = y;
        faction.warpZ = z;
        faction.warpYaw = 0;
        faction.warpPitch = 0;
        faction.hasWarp = true;
    }

    private int safeGroundY(World world, int x, int z) {
        for (int y = world.getHighestBlockYAt(x, z) + 1; y < world.getMaxHeight() - 1; y++) {
            Block feet = world.getBlockAt(x, y, z);
            Block head = world.getBlockAt(x, y + 1, z);
            Block floor = world.getBlockAt(x, y - 1, z);
            if (floor.getType().isSolid() && !floor.isPassable()
                && feet.isPassable() && head.isPassable()
                && !feet.isLiquid() && !head.isLiquid()) return y;
        }
        return world.getHighestBlockYAt(x, z) + 1;
    }

    String setWarp(Player player) {
        Faction faction = byPlayer(player.getUniqueId());
        if (faction == null || !faction.official) return "You need an official faction first.";
        if (!isLeader(player, faction)) return "Only the faction leader can move the faction warp.";
        Chunk chunk = player.getLocation().getChunk();
        ChunkKey key = new ChunkKey(chunk.getX(), chunk.getZ());
        if (!faction.worldId.equals(player.getWorld().getUID()) || !faction.chunks.contains(key))
            return "The warp must be set while standing inside your faction's claimed territory.";
        Location standing = player.getLocation();
        Location safe = warpLocationAt(standing);
        if (safe == null) return "Your current position is not safe for a faction warp.";
        faction.warpWorldId = standing.getWorld().getUID();
        faction.warpX = standing.getX();
        faction.warpY = standing.getY();
        faction.warpZ = standing.getZ();
        faction.warpYaw = standing.getYaw();
        faction.warpPitch = standing.getPitch();
        faction.hasWarp = true;
        save();
        return "Faction warp set to your exact current position.";
    }

    Location warpLocation(Faction faction) {
        if (faction == null || !faction.hasWarp || faction.warpWorldId == null) return null;
        World world = Bukkit.getWorld(faction.warpWorldId);
        if (world == null) return null;
        Location location = new Location(world, faction.warpX, faction.warpY, faction.warpZ, faction.warpYaw, faction.warpPitch);
        Block floor = world.getBlockAt(location.getBlockX(), location.getBlockY() - 1, location.getBlockZ());
        Block feet = world.getBlockAt(location);
        Block head = world.getBlockAt(location.getBlockX(), location.getBlockY() + 1, location.getBlockZ());
        if (!floor.getType().isSolid() || feet.isLiquid() || head.isLiquid() || !feet.isPassable() || !head.isPassable()) return null;
        return location;
    }

    Location warpLocationAt(Location location) {
        if (location == null || location.getWorld() == null) return null;
        World world = location.getWorld();
        Block floor = world.getBlockAt(location.getBlockX(), location.getBlockY() - 1, location.getBlockZ());
        Block feet = world.getBlockAt(location);
        Block head = world.getBlockAt(location.getBlockX(), location.getBlockY() + 1, location.getBlockZ());
        if (!floor.getType().isSolid() || feet.isLiquid() || head.isLiquid() || !feet.isPassable() || !head.isPassable()) return null;
        return location.clone();
    }

    String warp(Player player, String factionName) {
        Faction faction = byName(factionName);
        if (faction == null || !faction.official) return "Faction not found.";
        Location destination = warpLocation(faction);
        if (destination == null) return "That faction's warp is unavailable or unsafe.";
        return "WARP_READY:" + faction.name;
    }

    String expand(Player player) {
        Faction faction = byPlayer(player.getUniqueId());
        if (faction == null || !faction.official) return "You need an official faction claim first.";
        if (!isLeader(player, faction)) return "Only the faction leader can expand territory.";
        if (faction.expansionChunks < 1) return "Your faction has no expansion chunks. Earn points through eligible kills.";
        World world = Bukkit.getWorld(faction.worldId);
        if (world == null) return "The claim's world is unavailable.";
        Set<ChunkKey> candidates = new LinkedHashSet<>();
        for (ChunkKey key : faction.chunks) {
            candidates.add(new ChunkKey(key.x() + 1, key.z()));
            candidates.add(new ChunkKey(key.x() - 1, key.z()));
            candidates.add(new ChunkKey(key.x(), key.z() + 1));
            candidates.add(new ChunkKey(key.x(), key.z() - 1));
        }
        ChunkKey playerChunk = new ChunkKey(player.getLocation().getChunk().getX(), player.getLocation().getChunk().getZ());
        ChunkKey chosen = candidates.stream()
            .filter(key -> !faction.chunks.contains(key))
            .filter(key -> !isChunkUnavailable(world, key, faction))
            .min(Comparator.comparingInt(key -> Math.abs(key.x() - playerChunk.x()) + Math.abs(key.z() - playerChunk.z())))
            .orElse(null);
        if (chosen == null) return "Cannot expand: every adjacent chunk is claimed or protected by spawn.";
        faction.chunks.add(chosen);
        faction.expansionChunks--;
        rebuildBorders(faction);
        save();
        return "Faction expanded by 1 chunk. Remaining expansion chunks: " + faction.expansionChunks + ".";
    }

    private boolean isChunkUnavailable(World world, ChunkKey key, Faction except) {
        if (isSpawnProtected(world, key)) return true;
        for (Faction other : factions.values()) {
            if (other == except || !other.official || !world.getUID().equals(other.worldId)) continue;
            if (other.chunks.contains(key)) return true;
        }
        return false;
    }

    private boolean isSpawnProtected(World world, ChunkKey key) {
        int radius = Math.max(0, plugin.getConfig().getInt("spawn-protection-radius", 16));
        Location spawn = world.getSpawnLocation();
        int minX = key.x() << 4, minZ = key.z() << 4;
        int maxX = minX + 15, maxZ = minZ + 15;
        return maxX >= spawn.getBlockX() - radius && minX <= spawn.getBlockX() + radius
            && maxZ >= spawn.getBlockZ() - radius && minZ <= spawn.getBlockZ() + radius;
    }

    Faction claimAt(Location location) {
        if (location == null || location.getWorld() == null) return null;
        ChunkKey key = new ChunkKey(location.getBlockX() >> 4, location.getBlockZ() >> 4);
        for (Faction faction : factions.values()) {
            if (faction.official && location.getWorld().getUID().equals(faction.worldId) && faction.chunks.contains(key)) return faction;
        }
        return null;
    }

    String clearFactionCobwebs(Player player) {
        Faction faction = byPlayer(player.getUniqueId());
        if (faction == null || !faction.official) return "You need an official faction claim to use this command.";
        if (!isLeader(player, faction)) return "Only your faction leader can clear faction cobwebs.";
        World world = Bukkit.getWorld(faction.worldId);
        if (world == null) return "Your faction claim's world is unavailable.";

        int removed = 0;
        for (ChunkKey key : faction.chunks) {
            Chunk chunk = world.getChunkAt(key.x(), key.z());
            int minY = world.getMinHeight();
            int maxY = world.getMaxHeight();
            int startX = key.x() << 4;
            int startZ = key.z() << 4;
            for (int x = startX; x < startX + 16; x++) {
                for (int z = startZ; z < startZ + 16; z++) {
                    for (int y = minY; y < maxY; y++) {
                        Block block = chunk.getBlock(x & 15, y, z & 15);
                        if (block.getType() == Material.COBWEB) {
                            block.setType(Material.AIR, false);
                            removed++;
                        }
                    }
                }
            }
        }
        return "Cleared " + removed + " cobweb" + (removed == 1 ? "" : "s") + " from your faction territory.";
    }

    String clearFactionSponges(Player player) {
        Faction faction = byPlayer(player.getUniqueId());
        if (faction == null || !faction.official) return "You need an official faction claim to use this command.";
        if (!isLeader(player, faction)) return "Only your faction leader can clear faction sponges.";
        World world = Bukkit.getWorld(faction.worldId);
        if (world == null) return "Your faction claim's world is unavailable.";

        int removed = 0;
        for (ChunkKey key : faction.chunks) {
            Chunk chunk = world.getChunkAt(key.x(), key.z());
            int minY = world.getMinHeight();
            int maxY = world.getMaxHeight();
            int startX = key.x() << 4;
            int startZ = key.z() << 4;
            for (int x = startX; x < startX + 16; x++) {
                for (int z = startZ; z < startZ + 16; z++) {
                    for (int y = minY; y < maxY; y++) {
                        Block block = chunk.getBlock(x & 15, y, z & 15);
                        if (block.getType() == Material.SPONGE || block.getType() == Material.WET_SPONGE) {
                            block.setType(Material.AIR, false);
                            removed++;
                        }
                    }
                }
            }
        }
        return "Cleared " + removed + " sponge" + (removed == 1 ? "" : "s") + " from your faction territory.";
    }

    boolean isBorderBlock(Location location) {
        if (location == null || location.getWorld() == null) return false;
        Faction faction = claimAt(location);
        if (faction == null) return false;
        String prefix = location.getWorld().getUID() + ":" + location.getBlockX() + ":" +
            location.getBlockY() + ":" + location.getBlockZ() + ":";
        return faction.borderBlocks.stream().anyMatch(encoded -> encoded.startsWith(prefix));
    }

    void awardKill(Player killer, Player victim) {
        Faction faction = byPlayer(killer.getUniqueId());
        if (faction == null || !faction.official) return;
        UUID previous = faction.lastVictims.put(killer.getUniqueId(), victim.getUniqueId());
        Faction victimFaction = byPlayer(victim.getUniqueId());
        if ((victimFaction != null && victimFaction.id.equals(faction.id))
            || victim.getUniqueId().equals(previous)) {
            save();
            return;
        }
        // The defeated player must wear at least one diamond-tier armour piece.
        // Netherite armour also qualifies; naked/leather/iron/gold victims do not.
        boolean victimHasDiamondTierArmor = Arrays.stream(victim.getInventory().getArmorContents())
            .filter(Objects::nonNull).anyMatch(item -> switch (item.getType()) {
                case DIAMOND_HELMET, DIAMOND_CHESTPLATE, DIAMOND_LEGGINGS, DIAMOND_BOOTS,
                     NETHERITE_HELMET, NETHERITE_CHESTPLATE, NETHERITE_LEGGINGS, NETHERITE_BOOTS -> true;
                default -> false;
            });
        if (!victimHasDiamondTierArmor) {
            save();
            return;
        }

        // Rank-based kill rewards: #1 = 5, #2 = 3, #3 = 2,
        // and #4 or lower = 1 point.
        int pointsAwarded = 1;
        if (victimFaction != null && victimFaction.official) {
            List<Faction> standings = leaderboard();
            int victimRank = standings.indexOf(victimFaction) + 1;
            if (victimRank == 1) pointsAwarded = 5;
            else if (victimRank == 2) pointsAwarded = 3;
            else if (victimRank == 3) pointsAwarded = 2;
            else if (victimRank >= 4) pointsAwarded = 1;
        }
        faction.points += pointsAwarded;
        faction.expansionChunks += pointsAwarded;
        save();
        syncTopMaces();
    }


    boolean isFactionMace(ItemStack item) {
        if (item == null || item.getType() != Material.MACE || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(maceFactionKey, PersistentDataType.STRING);
    }

    UUID maceFactionId(ItemStack item) {
        if (!isFactionMace(item)) return null;
        try {
            return UUID.fromString(item.getItemMeta().getPersistentDataContainer().get(maceFactionKey, PersistentDataType.STRING));
        } catch (Exception ignored) { return null; }
    }

    ItemStack createFactionMace(Faction faction) {
        ItemStack mace = new ItemStack(Material.MACE);
        ItemMeta meta = mace.getItemMeta();
        meta.displayName(Component.text(faction.name, color(faction)));
        meta.lore(List.of(Component.text("RECONNAISSANCE SMP", NamedTextColor.GOLD),
            Component.text("Awarded to a top-three faction", NamedTextColor.GRAY)));
        meta.addEnchant(Enchantment.UNBREAKING, 3, true);
        meta.addEnchant(Enchantment.MENDING, 1, true);
        if (faction.breachMace) meta.addEnchant(Enchantment.BREACH, 2, true);
        else meta.addEnchant(Enchantment.DENSITY, 3, true);
        meta.getPersistentDataContainer().set(maceFactionKey, PersistentDataType.STRING, faction.id.toString());
        mace.setItemMeta(meta);
        return mace;
    }

    void recordMaceHolder(Player player) {
        Faction faction = byPlayer(player.getUniqueId());
        if (faction == null) return;
        boolean carriesMace = Arrays.stream(player.getInventory().getContents())
            .anyMatch(item -> faction.id.equals(maceFactionId(item)));
        if (carriesMace && !player.getUniqueId().equals(faction.maceHolder)) {
            faction.maceHolder = player.getUniqueId();
            save();
        }
    }

    void returnMaceToOwner(Faction faction, ItemStack item) {
        if (faction == null || item == null || item.getType().isAir()) return;
        faction.maceHolder = null;
        Player owner = Bukkit.getPlayer(faction.owner);
        if (owner == null) {
            pendingMaceReturns.put(faction.owner, item.clone());
            save();
            return;
        }
        Map<Integer, ItemStack> leftovers = owner.getInventory().addItem(item.clone());
        leftovers.values().forEach(left -> owner.getWorld().dropItemNaturally(owner.getLocation(), left));
        owner.sendMessage(Component.text("Your faction mace has been returned to you.", NamedTextColor.GOLD));
    }

    void deliverPendingMace(Player player) {
        ItemStack pending = pendingMaceReturns.remove(player.getUniqueId());
        if (pending == null) return;
        Map<Integer, ItemStack> leftovers = player.getInventory().addItem(pending);
        leftovers.values().forEach(left -> player.getWorld().dropItemNaturally(player.getLocation(), left));
        player.sendMessage(Component.text("Your faction mace was returned while you were offline.", NamedTextColor.GOLD));
        save();
    }

    String switchMace(Player player) {
        Faction faction = byPlayer(player.getUniqueId());
        if (faction == null || !faction.official) return "You must belong to an official faction to switch its mace.";
        if (!isLeader(player, faction)) return "Only the faction leader can switch the faction mace.";
        faction.breachMace = !faction.breachMace;
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (!faction.members.contains(online.getUniqueId())) continue;
            for (int slot = 0; slot < online.getInventory().getSize(); slot++) {
                ItemStack item = online.getInventory().getItem(slot);
                if (faction.id.equals(maceFactionId(item))) online.getInventory().setItem(slot, createFactionMace(faction));
            }
        }
        save();
        return "Faction mace switched to " + (faction.breachMace ? "Breach II" : "Density III") + ".";
    }

    void syncTopMaces() {
        List<Faction> top = leaderboard().stream().filter(f -> f.points >= 5).limit(3).toList();
        Set<UUID> winners = top.stream().map(f -> f.id).collect(Collectors.toSet());
        for (Player player : Bukkit.getOnlinePlayers()) {
            for (int slot = 0; slot < player.getInventory().getSize(); slot++) {
                ItemStack item = player.getInventory().getItem(slot);
                UUID factionId = maceFactionId(item);
                if (factionId == null) continue;
                Faction ownerFaction = factions.get(factionId);
                if (ownerFaction == null || !winners.contains(factionId) || !ownerFaction.members.contains(player.getUniqueId())) {
                    player.getInventory().setItem(slot, null);
                    if (ownerFaction != null && winners.contains(factionId)) returnMaceToOwner(ownerFaction, item);
                }
            }
        }
        for (Faction faction : top) {
            // A recorded holder owns the one existing mace even while offline.
            // Never mint a replacement just because that teammate is disconnected.
            if (faction.maceHolder != null) continue;

            // The mace belongs to the faction, not specifically to its leader.
            // Check every online teammate before issuing the faction's single mace.
            Player currentHolder = null;
            for (Player online : Bukkit.getOnlinePlayers()) {
                if (!faction.members.contains(online.getUniqueId())) continue;
                for (ItemStack item : online.getInventory().getContents()) {
                    if (faction.id.equals(maceFactionId(item))) {
                        currentHolder = online;
                        break;
                    }
                }
                if (currentHolder != null) break;
            }
            if (currentHolder != null) {
                faction.maceHolder = currentHolder.getUniqueId();
                continue;
            }

            // If nobody currently has it, give it to any online faction member.
            Player recipient = Bukkit.getOnlinePlayers().stream()
                .filter(online -> faction.members.contains(online.getUniqueId()))
                .findFirst().orElse(null);
            if (recipient == null) continue;

            Map<Integer, ItemStack> leftovers = recipient.getInventory().addItem(createFactionMace(faction));
            leftovers.values().forEach(left -> recipient.getWorld().dropItemNaturally(recipient.getLocation(), left));
            faction.maceHolder = recipient.getUniqueId();
            recipient.sendMessage(Component.text("Your faction is in the top three! You have received the " + faction.name + " mace.", NamedTextColor.GOLD));
        }
    }

    boolean isTopThreeFaction(UUID factionId) {
        return leaderboard().stream().filter(f -> f.points >= 5).limit(3).anyMatch(f -> f.id.equals(factionId));
    }

    void handleUnauthorizedMace(Player player, ItemStack item) {
        UUID factionId = maceFactionId(item);
        if (factionId == null) return;
        Faction faction = factions.get(factionId);
        if (faction != null && !faction.members.contains(player.getUniqueId())) returnMaceToOwner(faction, item);
    }

    List<Faction> leaderboard() {
        return factions.values().stream().filter(f -> f.official)
            .sorted(Comparator.comparingInt((Faction f) -> f.points).reversed().thenComparing(f -> f.name, String.CASE_INSENSITIVE_ORDER))
            .toList();
    }

    String info(Faction faction) {
        String members = faction.members.stream().map(id -> {
            OfflinePlayer p = Bukkit.getOfflinePlayer(id);
            return (id.equals(faction.owner) ? "§6" : "§f") + (p.getName() == null ? id.toString().substring(0, 8) : p.getName()) +
                (id.equals(faction.owner) ? " (Leader)" : "");
        }).collect(Collectors.joining("§7, "));
        int rank = leaderboard().indexOf(faction) + 1;
        String center = "Not claimed";
        if (faction.official && !faction.chunks.isEmpty()) {
            double x = faction.chunks.stream().mapToInt(c -> c.x() * 16 + 8).average().orElse(0);
            double z = faction.chunks.stream().mapToInt(c -> c.z() * 16 + 8).average().orElse(0);
            center = "X " + Math.round(x) + ", Z " + Math.round(z);
        }
        String alliances = faction.allies.stream().map(factions::get).filter(Objects::nonNull)
            .map(f -> f.name).sorted(String.CASE_INSENSITIVE_ORDER).collect(Collectors.joining("§7, "));
        if (alliances.isEmpty()) alliances = "None";
        return "§6§l" + faction.name + "\n§eLeader: §f" + Optional.ofNullable(Bukkit.getOfflinePlayer(faction.owner).getName()).orElse("Unknown") +
            "\n§eMembers: §f" + members + "\n§ePoints: §f" + faction.points + "\n§eRank: §f" + (rank == 0 ? "Unranked" : "#" + rank) +
            "\n§eExpansion chunks: §f" + faction.expansionChunks + "\n§eClaim centre: §f" + center +
            "\n§eAlliances: §f" + alliances;
    }

    void setColor(Faction faction, String color) { faction.color = color.toLowerCase(Locale.ROOT); save(); }
    NamedTextColor color(Faction faction) {
        return switch (faction.color.toLowerCase(Locale.ROOT)) {
            case "black" -> NamedTextColor.BLACK; case "dark_blue" -> NamedTextColor.DARK_BLUE;
            case "dark_green" -> NamedTextColor.DARK_GREEN; case "dark_aqua" -> NamedTextColor.DARK_AQUA;
            case "dark_red" -> NamedTextColor.DARK_RED; case "dark_purple" -> NamedTextColor.DARK_PURPLE;
            case "gold" -> NamedTextColor.GOLD; case "gray", "grey" -> NamedTextColor.GRAY;
            case "dark_gray", "dark_grey" -> NamedTextColor.DARK_GRAY; case "blue" -> NamedTextColor.BLUE;
            case "green" -> NamedTextColor.GREEN; case "aqua" -> NamedTextColor.AQUA;
            case "red" -> NamedTextColor.RED; case "light_purple", "pink" -> NamedTextColor.LIGHT_PURPLE;
            case "yellow" -> NamedTextColor.YELLOW; default -> NamedTextColor.WHITE;
        };
    }

    private void restoreBorders(Faction faction) {
        World world = faction.worldId == null ? null : Bukkit.getWorld(faction.worldId);
        if (world == null) return;
        for (String encoded : new ArrayList<>(faction.borderBlocks)) {
            String[] parts = encoded.split(":", 5);
            if (parts.length < 4) continue;
            try {
                Block block = world.getBlockAt(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                if (block.getType() != Material.GOLD_BLOCK) continue;
                if (parts.length == 5) {
                    String original = new String(Base64.getUrlDecoder().decode(parts[4]), java.nio.charset.StandardCharsets.UTF_8);
                    block.setBlockData(Bukkit.createBlockData(original), false);
                } else {
                    block.setType(Material.AIR, false);
                }
            } catch (Exception ignored) { }
        }
        faction.borderBlocks.clear();
    }

    private int findTerrainSurfaceY(World world, int x, int z) {
        for (int y = world.getMaxHeight() - 1; y >= world.getMinHeight(); y--) {
            Block block = world.getBlockAt(x, y, z);
            Material type = block.getType();
            if (!type.isSolid() || block.isPassable()) continue;
            if (Tag.LEAVES.isTagged(type) || Tag.LOGS.isTagged(type)) continue;
            if (type == Material.BEEHIVE || type == Material.BEE_NEST || type == Material.MUSHROOM_STEM
                    || type == Material.BROWN_MUSHROOM_BLOCK || type == Material.RED_MUSHROOM_BLOCK) continue;
            return y;
        }
        return world.getMinHeight();
    }

    private void rebuildBorders(Faction faction) {
        World world = Bukkit.getWorld(faction.worldId);
        if (world == null) return;
        restoreBorders(faction);
        for (ChunkKey key : faction.chunks) {
            for (int x = key.x() << 4; x < (key.x() << 4) + 16; x++) {
                for (int z = key.z() << 4; z < (key.z() << 4) + 16; z++) {
                    boolean edge = !faction.chunks.contains(new ChunkKey((x - 1) >> 4, z >> 4))
                        || !faction.chunks.contains(new ChunkKey((x + 1) >> 4, z >> 4))
                        || !faction.chunks.contains(new ChunkKey(x >> 4, (z - 1) >> 4))
                        || !faction.chunks.contains(new ChunkKey(x >> 4, (z + 1) >> 4));
                    if (!edge) continue;
                    int y = findTerrainSurfaceY(world, x, z);
                    Block block = world.getBlockAt(x, y, z);
                    if (block.getType() == Material.BEDROCK || block.getType() == Material.BARRIER) continue;
                    String original = block.getBlockData().getAsString();
                    String encodedOriginal = Base64.getUrlEncoder().withoutPadding().encodeToString(original.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    block.setType(Material.GOLD_BLOCK, false);
                    faction.borderBlocks.add(world.getUID() + ":" + x + ":" + y + ":" + z + ":" + encodedOriginal);
                }
            }
        }
    }
    private void load() {
        if (!file.exists()) return;
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection pending = yaml.getConfigurationSection("pendingMaceReturns");
        if (pending != null) {
            for (String ownerId : pending.getKeys(false)) {
                try {
                    ItemStack item = pending.getItemStack(ownerId);
                    if (item != null) pendingMaceReturns.put(UUID.fromString(ownerId), item);
                } catch (Exception ex) {
                    plugin.getLogger().warning("Could not load pending faction mace for " + ownerId);
                }
            }
        }
        ConfigurationSection root = yaml.getConfigurationSection("factions");
        if (root == null) return;
        for (String idText : root.getKeys(false)) {
            try {
                UUID id = UUID.fromString(idText);
                ConfigurationSection s = root.getConfigurationSection(idText);
                if (s == null) continue;
                UUID owner = UUID.fromString(s.getString("owner"));
                Faction f = new Faction(id, s.getString("name", "Faction"), owner);
                f.members.clear();
                for (String ally : s.getStringList("allies")) f.allies.add(UUID.fromString(ally));
                for (String request : s.getStringList("allianceRequests")) f.allianceRequests.add(UUID.fromString(request));
                for (String member : s.getStringList("members")) f.members.add(UUID.fromString(member));
                f.points = s.getInt("points");
                f.expansionChunks = s.getInt("expansionChunks");
                f.official = s.getBoolean("official");
                f.color = s.getString("color", "white");
                f.breachMace = s.getBoolean("breachMace", false);
                String maceHolder = s.getString("maceHolder");
                if (maceHolder != null && !maceHolder.isBlank()) f.maceHolder = UUID.fromString(maceHolder);
                String warpWorld = s.getString("warp.world");
                if (warpWorld != null && !warpWorld.isBlank()) {
                    f.warpWorldId = UUID.fromString(warpWorld);
                    f.warpX = s.getDouble("warp.x"); f.warpY = s.getDouble("warp.y"); f.warpZ = s.getDouble("warp.z");
                    f.warpYaw = (float) s.getDouble("warp.yaw"); f.warpPitch = (float) s.getDouble("warp.pitch");
                    f.hasWarp = s.getBoolean("warp.enabled", true);
                }
                String world = s.getString("world");
                if (world != null && !world.isBlank()) f.worldId = UUID.fromString(world);
                for (String chunk : s.getStringList("chunks")) f.chunks.add(ChunkKey.decode(chunk));
                f.borderBlocks.addAll(s.getStringList("borderBlocks"));
                ConfigurationSection kills = s.getConfigurationSection("lastVictims");
                if (kills != null) for (String killer : kills.getKeys(false)) f.lastVictims.put(UUID.fromString(killer), UUID.fromString(kills.getString(killer)));
                factions.put(id, f);
            } catch (Exception ex) {
                plugin.getLogger().warning("Skipped invalid faction entry " + idText + ": " + ex.getMessage());
            }
        }
    }

    void save() {
        if (!plugin.getDataFolder().exists()) plugin.getDataFolder().mkdirs();
        YamlConfiguration yaml = new YamlConfiguration();
        for (Faction f : factions.values()) {
            String path = "factions." + f.id;
            yaml.set(path + ".name", f.name);
            yaml.set(path + ".owner", f.owner.toString());
            yaml.set(path + ".members", f.members.stream().map(UUID::toString).toList());
            yaml.set(path + ".allies", f.allies.stream().map(UUID::toString).toList());
            yaml.set(path + ".allianceRequests", f.allianceRequests.stream().map(UUID::toString).toList());
            yaml.set(path + ".points", f.points);
            yaml.set(path + ".expansionChunks", f.expansionChunks);
            yaml.set(path + ".official", f.official);
            yaml.set(path + ".color", f.color);
            yaml.set(path + ".breachMace", f.breachMace);
            if (f.maceHolder != null) yaml.set(path + ".maceHolder", f.maceHolder.toString());
            yaml.set(path + ".warp.world", f.warpWorldId == null ? null : f.warpWorldId.toString());
            yaml.set(path + ".warp.x", f.warpX); yaml.set(path + ".warp.y", f.warpY); yaml.set(path + ".warp.z", f.warpZ);
            yaml.set(path + ".warp.yaw", f.warpYaw); yaml.set(path + ".warp.pitch", f.warpPitch);
            yaml.set(path + ".warp.enabled", f.hasWarp);
            yaml.set(path + ".world", f.worldId == null ? null : f.worldId.toString());
            yaml.set(path + ".chunks", f.chunks.stream().map(ChunkKey::encode).toList());
            yaml.set(path + ".borderBlocks", new ArrayList<>(f.borderBlocks));
            for (Map.Entry<UUID, UUID> entry : f.lastVictims.entrySet())
                yaml.set(path + ".lastVictims." + entry.getKey(), entry.getValue().toString());
        }
        for (Map.Entry<UUID, ItemStack> entry : pendingMaceReturns.entrySet())
            yaml.set("pendingMaceReturns." + entry.getKey(), entry.getValue());
        try { yaml.save(file); }
        catch (IOException ex) { plugin.getLogger().severe("Could not save factions.yml: " + ex.getMessage()); }
    }
}
