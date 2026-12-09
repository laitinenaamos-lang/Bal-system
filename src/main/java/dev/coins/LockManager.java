package dev.coins;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.OfflinePlayer;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Door;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.minecart.ExplosiveMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.BlockInventoryHolder;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.block.DoubleChest;

import java.io.File;
import java.io.IOException;
import java.util.*;

public class LockManager implements Listener, CommandExecutor, TabCompleter {
    static final class Lock {
        UUID owner;
        final Set<UUID> trusted = new HashSet<>();
        final Set<String> blocks = new HashSet<>();
    }

    private static final Set<Material> STATIONS = EnumSet.of(
            Material.CRAFTING_TABLE, Material.ANVIL, Material.CHIPPED_ANVIL, Material.DAMAGED_ANVIL,
            Material.ENCHANTING_TABLE, Material.GRINDSTONE, Material.SMITHING_TABLE, Material.LOOM,
            Material.CARTOGRAPHY_TABLE, Material.STONECUTTER, Material.BEACON, Material.LECTERN);

    private final CoinsPlugin plugin;
    private final NamespacedKey keyTag;
    private final File file;
    private final Map<String, Lock> index = new HashMap<>();
    private final List<Lock> all = new ArrayList<>();

    public LockManager(CoinsPlugin plugin) {
        this.plugin = plugin;
        this.keyTag = new NamespacedKey(plugin, "lock_key");
        this.file = new File(plugin.getDataFolder(), "locks.yml");
        load();
    }

    // ------------------------------------------------------------ persistence

    private void load() {
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        for (Map<?, ?> m : y.getMapList("locks")) {
            try {
                Lock l = new Lock();
                l.owner = UUID.fromString(String.valueOf(m.get("owner")));
                Object tr = m.get("trusted");
                if (tr instanceof List<?> list) for (Object o : list) l.trusted.add(UUID.fromString(String.valueOf(o)));
                Object bl = m.get("blocks");
                if (bl instanceof List<?> list) for (Object o : list) l.blocks.add(String.valueOf(o));
                all.add(l);
                for (String k : l.blocks) index.put(k, l);
            } catch (IllegalArgumentException ignored) { }
        }
    }

    public void save() {
        YamlConfiguration y = new YamlConfiguration();
        List<Map<String, Object>> list = new ArrayList<>();
        for (Lock l : all) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("owner", l.owner.toString());
            List<String> tr = new ArrayList<>();
            for (UUID u : l.trusted) tr.add(u.toString());
            m.put("trusted", tr);
            m.put("blocks", new ArrayList<>(l.blocks));
            list.add(m);
        }
        y.set("locks", list);
        try {
            plugin.getDataFolder().mkdirs();
            y.save(file);
        } catch (IOException e) {
            plugin.getLogger().severe("Could not save locks: " + e.getMessage());
        }
    }

    // ---------------------------------------------------------------- helpers

    private static Block canonical(Block b) {
        if (b.getBlockData() instanceof Door d && d.getHalf() == Bisected.Half.TOP) return b.getRelative(BlockFace.DOWN);
        return b;
    }

    private static String keyOf(Block b) {
        Block c = canonical(b);
        return c.getWorld().getName() + ";" + c.getX() + ";" + c.getY() + ";" + c.getZ();
    }

    private Lock get(Block b) {
        return index.get(keyOf(b));
    }

    public boolean isLocked(Block b) {
        return get(b) != null;
    }

    public boolean canUse(Block b, UUID p) {
        Lock l = get(b);
        return l == null || canUse(l, p);
    }

    private static boolean canUse(Lock l, UUID p) {
        return l.owner.equals(p) || l.trusted.contains(p);
    }

    private boolean lockable(Block b) {
        Material t = b.getType();
        if (Tag.DOORS.isTagged(t) || Tag.TRAPDOORS.isTagged(t) || Tag.FENCE_GATES.isTagged(t)) return true;
        if (STATIONS.contains(t)) return true;
        return b.getState(false) instanceof Container;
    }

    /** All blocks that belong together (both halves of a double chest). */
    private List<Block> connected(Block b) {
        List<Block> out = new ArrayList<>();
        if (b.getState(false) instanceof Chest chest && chest.getInventory() instanceof DoubleChestInventory dci) {
            out.add(dci.getLeftSide().getLocation().getBlock());
            out.add(dci.getRightSide().getLocation().getBlock());
        } else {
            out.add(canonical(b));
        }
        return out;
    }

    private void addLock(Block b, UUID owner) {
        Lock l = new Lock();
        l.owner = owner;
        for (Block x : connected(b)) {
            String k = keyOf(x);
            l.blocks.add(k);
            index.put(k, l);
        }
        all.add(l);
        save();
    }

    private void removeBlock(Block b) {
        String k = keyOf(b);
        Lock l = index.remove(k);
        if (l == null) return;
        l.blocks.remove(k);
        if (l.blocks.isEmpty()) all.remove(l);
        save();
    }

    private Lock lockOf(InventoryHolder h) {
        if (h instanceof DoubleChest dc) {
            Lock l = lockOf(dc.getLeftSide(false));
            return l != null ? l : lockOf(dc.getRightSide(false));
        }
        if (h instanceof BlockInventoryHolder bih) return get(bih.getBlock());
        return null;
    }

    private static String ownerName(Lock l) {
        String n = Bukkit.getOfflinePlayer(l.owner).getName();
        return n == null ? "someone" : n;
    }

    private void denied(Player p, Lock l) {
        p.sendActionBar(Component.text("This block is locked by " + ownerName(l), NamedTextColor.RED));
    }

    // ------------------------------------------------------------------- keys

    public ItemStack createKey(int amount) {
        ItemStack k = new ItemStack(Material.TRIPWIRE_HOOK, amount);
        ItemMeta m = k.getItemMeta();
        m.displayName(Component.text("Key", NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false));
        m.getPersistentDataContainer().set(keyTag, PersistentDataType.BYTE, (byte) 1);
        String model = plugin.getConfig().getString("key.item-model", "");
        if (model == null || model.isBlank()) model = "coins:key"; // bundled key texture
        if (!model.equalsIgnoreCase("none")) {
            NamespacedKey nk = NamespacedKey.fromString(model);
            if (nk != null) m.setItemModel(nk);
        }
        k.setItemMeta(m);
        return k;
    }

    private boolean isKey(ItemStack it) {
        return it != null && it.hasItemMeta()
                && it.getItemMeta().getPersistentDataContainer().has(keyTag, PersistentDataType.BYTE);
    }

    // --------------------------------------------------------------- commands

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] a) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Players only.");
            return true;
        }
        if (cmd.getName().equalsIgnoreCase("givekey")) {
            int n = 1;
            if (a.length > 0) {
                try {
                    n = Math.max(1, Math.min(64, Integer.parseInt(a[0])));
                } catch (NumberFormatException ignored) { }
            }
            for (ItemStack left : p.getInventory().addItem(createKey(n)).values()) {
                p.getWorld().dropItemNaturally(p.getLocation(), left);
            }
            p.sendMessage(Component.text("You received " + n + " key" + (n == 1 ? "" : "s") + ".", NamedTextColor.GRAY));
            return true;
        }
        if (a.length < 2) {
            p.sendMessage(Component.text("Usage: /key <trust|untrust> <player>", NamedTextColor.RED));
            return true;
        }
        Block t = p.getTargetBlockExact(6);
        Lock l = t == null ? null : get(t);
        if (l == null) {
            p.sendMessage(Component.text("Look at a locked block first.", NamedTextColor.RED));
            return true;
        }
        OfflinePlayer target = EconomyCommands.resolve(a[1]);
        if (target == null) {
            p.sendMessage(Component.text("Player not found.", NamedTextColor.RED));
            return true;
        }
        String tn = target.getName() == null ? a[1] : target.getName();
        switch (a[0].toLowerCase(Locale.ROOT)) {
            case "trust" -> {
                if (!canUse(l, p.getUniqueId())) {
                    denied(p, l);
                    return true;
                }
                if (target.getUniqueId().equals(l.owner)) {
                    p.sendMessage(Component.text("That player already owns it.", NamedTextColor.RED));
                    return true;
                }
                l.trusted.add(target.getUniqueId());
                save();
                p.sendMessage(Component.text("Now trusting " + tn + ".", NamedTextColor.GRAY));
            }
            case "untrust" -> {
                if (!l.owner.equals(p.getUniqueId())) {
                    p.sendMessage(Component.text("Only the original owner can untrust players.", NamedTextColor.RED));
                    return true;
                }
                if (l.trusted.remove(target.getUniqueId())) {
                    save();
                    p.sendMessage(Component.text("No longer trusting " + tn + ".", NamedTextColor.GRAY));
                } else {
                    p.sendMessage(Component.text(tn + " isn't trusted.", NamedTextColor.RED));
                }
            }
            default -> p.sendMessage(Component.text("Usage: /key <trust|untrust> <player>", NamedTextColor.RED));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] a) {
        List<String> out = new ArrayList<>();
        if (!cmd.getName().equalsIgnoreCase("key")) return out;
        if (a.length == 1) {
            for (String s : List.of("trust", "untrust")) if (s.startsWith(a[0].toLowerCase(Locale.ROOT))) out.add(s);
        } else if (a.length == 2) {
            for (Player p : Bukkit.getOnlinePlayers()) if (p.getName().toLowerCase(Locale.ROOT).startsWith(a[1].toLowerCase(Locale.ROOT))) out.add(p.getName());
        }
        return out;
    }

    // ----------------------------------------------------------------- events

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Block b = e.getClickedBlock();
        if (b == null) return;
        Player p = e.getPlayer();
        Lock l = get(b);
        if (e.getHand() == EquipmentSlot.HAND && isKey(p.getInventory().getItemInMainHand()) && lockable(b)) {
            e.setCancelled(true);
            if (l != null) {
                if (canUse(l, p.getUniqueId())) p.sendActionBar(Component.text("Already locked.", NamedTextColor.GRAY));
                else denied(p, l);
                return;
            }
            ItemStack hand = p.getInventory().getItemInMainHand();
            hand.setAmount(hand.getAmount() - 1);
            p.getInventory().setItemInMainHand(hand.getAmount() <= 0 ? null : hand);
            addLock(b, p.getUniqueId());
            p.getWorld().playSound(b.getLocation(), Sound.BLOCK_VAULT_REJECT_REWARDED_PLAYER, 1f, 1f);
            return;
        }
        if (l != null && !canUse(l, p.getUniqueId())) {
            e.setCancelled(true);
            denied(p, l);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlaceKey(BlockPlaceEvent e) {
        if (isKey(e.getItemInHand())) {
            e.setCancelled(true);
            return;
        }
        Block b = e.getBlockPlaced();
        if (b.getType() != Material.CHEST && b.getType() != Material.TRAPPED_CHEST) return;
        for (BlockFace f : new BlockFace[]{BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST}) {
            Block n = b.getRelative(f);
            if (n.getType() != b.getType()) continue;
            Lock l = get(n);
            if (l == null) continue;
            if (!canUse(l, e.getPlayer().getUniqueId())) {
                e.setCancelled(true);
                denied(e.getPlayer(), l);
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                String k = keyOf(b);
                l.blocks.add(k);
                index.put(k, l);
                save();
            });
            return;
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onBreak(BlockBreakEvent e) {
        Lock l = get(e.getBlock());
        if (l == null) return;
        if (l.owner.equals(e.getPlayer().getUniqueId())) return; // the owner may break their own locked block
        e.setCancelled(true);
        denied(e.getPlayer(), l);
    }

    /** Once the owner's break actually went through, drop the lock for that block. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreakDone(BlockBreakEvent e) {
        Lock l = get(e.getBlock());
        if (l != null && l.owner.equals(e.getPlayer().getUniqueId())) removeBlock(e.getBlock());
    }

    @EventHandler
    public void onBurn(BlockBurnEvent e) {
        if (get(e.getBlock()) != null) e.setCancelled(true);
    }

    @EventHandler
    public void onEntityChange(EntityChangeBlockEvent e) {
        if (get(e.getBlock()) != null) e.setCancelled(true);
    }

    @EventHandler
    public void onPistonExtend(BlockPistonExtendEvent e) {
        for (Block b : e.getBlocks()) if (get(b) != null) {
            e.setCancelled(true);
            return;
        }
    }

    @EventHandler
    public void onPistonRetract(BlockPistonRetractEvent e) {
        for (Block b : e.getBlocks()) if (get(b) != null) {
            e.setCancelled(true);
            return;
        }
    }

    @EventHandler
    public void onEntityExplode(EntityExplodeEvent e) {
        boolean tnt = e.getEntity() instanceof TNTPrimed || e.getEntity() instanceof ExplosiveMinecart;
        explosion(e.blockList(), tnt);
    }

    @EventHandler
    public void onBlockExplode(BlockExplodeEvent e) {
        explosion(e.blockList(), false);
    }

    private void explosion(List<Block> blocks, boolean destroyLocks) {
        Iterator<Block> it = blocks.iterator();
        while (it.hasNext()) {
            Block b = it.next();
            if (get(b) == null) continue;
            if (destroyLocks) removeBlock(b);
            else it.remove();
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(InventoryMoveItemEvent e) {
        if (lockOf(e.getSource().getHolder(false)) != null || lockOf(e.getDestination().getHolder(false)) != null) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent e) {
        Lock l = lockOf(e.getInventory().getHolder(false));
        if (l != null && e.getPlayer() instanceof Player p && !canUse(l, p.getUniqueId())) {
            e.setCancelled(true);
            denied(p, l);
        }
    }
}
