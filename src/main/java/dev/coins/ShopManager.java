package dev.coins;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.WallSign;
import org.bukkit.block.sign.SignSide;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.util.RayTraceResult;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionType;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalDouble;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sign shops.
 * Line 1: owner name (filled in automatically)  Line 2: amount per transaction
 * Line 3: "B 50 S 10" (buy price / sell price)    Line 4: item name (e.g. Diamond, or Potion:swiftness)
 */
public class ShopManager implements Listener, CommandExecutor, TabCompleter {
    /** Owner id stored on admin shop signs. Admin shops have infinite stock and a bottomless wallet. */
    static final UUID ADMIN = new UUID(0L, 0L);
    private static final String ADMIN_NAME = "Server";

    private static final Pattern PRICE = Pattern.compile(
            "^(?:B\\s*([0-9]+(?:[.,][0-9]+)?[kmb]?))?\\s*(?:S\\s*([0-9]+(?:[.,][0-9]+)?[kmb]?))?$",
            Pattern.CASE_INSENSITIVE);

    record ShopItem(Material mat, String potion) {}
    record Shop(UUID owner, int qty, Double buy, Double sell, ShopItem item, Block chestBlock) {}

    private final CoinsPlugin plugin;
    private final NamespacedKey ownerKey;

    public ShopManager(CoinsPlugin plugin) {
        this.plugin = plugin;
        this.ownerKey = new NamespacedKey(plugin, "shop_owner");
    }

    // ---------------------------------------------------------------- parsing

    private static String plain(Component c) {
        return PlainTextComponentSerializer.plainText().serialize(c).trim();
    }

    private static Integer parseQty(String s) {
        try {
            int v = Integer.parseInt(s.trim());
            return v > 0 ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** returns {buy, sell} (either may be null) or null if the line is not a price line */
    private static Double[] parsePrices(String line) {
        Matcher m = PRICE.matcher(line.trim());
        if (!m.matches() || (m.group(1) == null && m.group(2) == null)) return null;
        Double buy = null, sell = null;
        if (m.group(1) != null) {
            OptionalDouble d = Util.parse(m.group(1));
            if (d.isEmpty()) return null;
            buy = d.getAsDouble();
        }
        if (m.group(2) != null) {
            OptionalDouble d = Util.parse(m.group(2));
            if (d.isEmpty()) return null;
            sell = d.getAsDouble();
        }
        return new Double[]{buy, sell};
    }

    static ShopItem parseItem(String line) {
        String t = line.trim();
        String pot = null;
        int c = t.indexOf(':');
        if (c > 0) {
            pot = t.substring(c + 1).trim().toLowerCase().replace(' ', '_');
            t = t.substring(0, c);
        }
        Material m = Material.getMaterial(t.trim().toUpperCase().replace(' ', '_').replace('-', '_'));
        if (m == null || !m.isItem() || m.isAir()) return null;
        boolean potionLike = m == Material.POTION || m == Material.SPLASH_POTION
                || m == Material.LINGERING_POTION || m == Material.TIPPED_ARROW;
        if (potionLike) {
            if (pot == null || Registry.POTION.get(NamespacedKey.minecraft(pot)) == null) return null;
        } else if (pot != null) {
            return null;
        }
        return new ShopItem(m, pot);
    }

    private static boolean matches(ItemStack s, ShopItem it) {
        if (s == null || s.getType() != it.mat()) return false;
        if (it.potion() == null) return !s.hasItemMeta();
        if (!(s.getItemMeta() instanceof PotionMeta pm)) return false;
        PotionType t = pm.getBasePotionType();
        return t != null && t.getKey().getKey().equals(it.potion());
    }

    private static ItemStack make(ShopItem it, int amount) {
        ItemStack s = new ItemStack(it.mat(), amount);
        if (it.potion() != null) {
            PotionMeta pm = (PotionMeta) s.getItemMeta();
            PotionType t = Registry.POTION.get(NamespacedKey.minecraft(it.potion()));
            if (t != null) pm.setBasePotionType(t);
            s.setItemMeta(pm);
        }
        return s;
    }

    private static int count(ItemStack[] contents, ShopItem it) {
        int n = 0;
        for (ItemStack s : contents) if (matches(s, it)) n += s.getAmount();
        return n;
    }

    private static int capacity(ItemStack[] contents, ShopItem it) {
        int max = it.mat().getMaxStackSize();
        int free = 0;
        for (ItemStack s : contents) {
            if (s == null || s.getType().isAir()) free += max;
            else if (matches(s, it)) free += Math.max(0, max - s.getAmount());
        }
        return free;
    }

    private static void remove(Inventory inv, int slots, ShopItem it, int amount) {
        for (int i = 0; i < slots && amount > 0; i++) {
            ItemStack s = inv.getItem(i);
            if (!matches(s, it)) continue;
            int take = Math.min(amount, s.getAmount());
            amount -= take;
            if (take >= s.getAmount()) inv.setItem(i, null);
            else {
                s.setAmount(s.getAmount() - take);
                inv.setItem(i, s);
            }
        }
    }

    private static boolean isEmpty(ItemStack[] contents) {
        for (ItemStack s : contents) if (s != null && !s.getType().isAir()) return false;
        return true;
    }

    private Block attachedContainer(Block signBlock) {
        BlockData bd = signBlock.getBlockData();
        Block base = (bd instanceof WallSign ws)
                ? signBlock.getRelative(ws.getFacing().getOppositeFace())
                : signBlock.getRelative(BlockFace.DOWN);
        Material t = base.getType();
        if (t == Material.CHEST || t == Material.TRAPPED_CHEST || t == Material.BARREL) return base;
        return null;
    }

    private Shop readShop(Block b) {
        if (!Tag.SIGNS.isTagged(b.getType()) || !(b.getState() instanceof Sign sign)) return null;
        String owner = sign.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        if (owner == null) return null;
        Integer qty = parseQty(plain(sign.getSide(Side.FRONT).line(1)));
        Double[] pr = parsePrices(plain(sign.getSide(Side.FRONT).line(2)));
        ShopItem item = parseItem(plain(sign.getSide(Side.FRONT).line(3)));
        Block chest = attachedContainer(b);
        if (qty == null || pr == null || item == null || chest == null) return null;
        return new Shop(UUID.fromString(owner), qty, pr[0], pr[1], item, chest);
    }

    // --------------------------------------------------------------- creation

    @EventHandler
    public void onSign(SignChangeEvent e) {
        Block b = e.getBlock();
        if (isAdminSign(b)) {
            handleAdminEdit(e);
            return;
        }
        if (e.getSide() != Side.FRONT) return;
        Block chest = attachedContainer(b);
        if (chest == null) return;
        Integer qty = parseQty(plain(e.line(1)));
        Double[] pr = parsePrices(plain(e.line(2)));
        if (qty == null || pr == null) return; // just a normal sign
        Player p = e.getPlayer();
        ShopItem item = parseItem(plain(e.line(3)));
        if (item == null) {
            p.sendMessage(Component.text("Unknown item on line 4.", NamedTextColor.RED));
            e.setCancelled(true);
            return;
        }
        LockManager locks = plugin.getLocks();
        if (locks.isLocked(chest) && !locks.canUse(chest, p.getUniqueId())) {
            p.sendMessage(Component.text("That chest is locked.", NamedTextColor.RED));
            e.setCancelled(true);
            return;
        }
        Inventory inv = ((Container) chest.getState()).getInventory();
        ItemStack[] contents = inv.getStorageContents();
        if (!isEmpty(contents) && count(contents, item) == 0) {
            p.sendMessage(Component.text("The item doesn't match the chest contents.", NamedTextColor.RED));
            e.setCancelled(true);
            return;
        }
        e.line(0, Component.text(p.getName()));
        UUID owner = p.getUniqueId();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (b.getState() instanceof Sign sg) {
                sg.getPersistentDataContainer().set(ownerKey, PersistentDataType.STRING, owner.toString());
                sg.setWaxed(true);
                sg.update();
            }
        });
        p.sendMessage(Component.text("Shop created.", NamedTextColor.GRAY));
    }

    @EventHandler
    public void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        if (!Tag.SIGNS.isTagged(b.getType()) || !(b.getState() instanceof Sign sg)) return;
        String owner = sg.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        if (owner == null) return;
        Player p = e.getPlayer();
        if (!owner.equals(p.getUniqueId().toString()) && !p.hasPermission("coins.admin")) e.setCancelled(true);
    }

    // ------------------------------------------------------------ transactions

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        Action a = e.getAction();
        if (a != Action.RIGHT_CLICK_BLOCK && a != Action.LEFT_CLICK_BLOCK) return;
        Block b = e.getClickedBlock();
        if (b == null || !Tag.SIGNS.isTagged(b.getType())) return;
        Shop shop = readShop(b);
        if (shop == null) return;
        Player p = e.getPlayer();
        boolean owner = shop.owner().equals(p.getUniqueId());
        if (owner && a == Action.LEFT_CLICK_BLOCK) return; // allow the owner to break it
        e.setCancelled(true);
        if (owner) {
            if (a == Action.RIGHT_CLICK_BLOCK) p.sendMessage(Component.text("This is your shop.", NamedTextColor.GRAY));
            return;
        }
        if (a == Action.RIGHT_CLICK_BLOCK) buy(p, shop, p.isSneaking());
        else sell(p, shop, p.isSneaking());
    }

    private static Component itemName(ShopItem it, int amount) {
        return Component.text(amount + "x ").append(make(it, 1).effectiveName());
    }

    private void buy(Player p, Shop s, boolean stack) {
        if (s.buy() == null) {
            p.sendMessage(Component.text("This shop doesn't sell items.", NamedTextColor.RED));
            return;
        }
        boolean admin = s.owner().equals(ADMIN);
        int amount = stack ? s.item().mat().getMaxStackSize() : s.qty();
        Inventory inv = null;
        if (!admin) {
            inv = ((Container) s.chestBlock().getState()).getInventory();
            ItemStack[] contents = inv.getStorageContents();
            if (count(contents, s.item()) < amount) {
                p.sendMessage(Component.text(isEmpty(contents) ? "Shop out of stock" : "Out of stock", NamedTextColor.RED));
                return;
            }
        }
        double price = Util.round(s.buy() * amount / s.qty());
        BalanceManager bm = plugin.getBalances();
        if (!bm.has(p.getUniqueId(), price)) {
            p.sendMessage(Component.text("You don't have enough coins.", NamedTextColor.RED));
            return;
        }
        if (capacity(p.getInventory().getStorageContents(), s.item()) < amount) {
            p.sendMessage(Component.text("Not enough inventory space.", NamedTextColor.RED));
            return;
        }
        if (!admin) remove(inv, inv.getSize(), s.item(), amount);
        p.getInventory().addItem(make(s.item(), amount));
        bm.withdraw(p.getUniqueId(), price);
        if (!admin) bm.deposit(s.owner(), price); // admin shop: the coins just vanish
        p.sendMessage(Component.text("You bought ", NamedTextColor.GRAY).append(itemName(s.item(), amount))
                .append(Component.text(" for ")).append(Util.coins(price)));
        if (admin) return;
        Player o = Bukkit.getPlayer(s.owner());
        if (o != null) {
            o.sendMessage(Component.text(p.getName() + " bought ", NamedTextColor.GRAY).append(itemName(s.item(), amount))
                    .append(Component.text(" from your shop for ")).append(Util.coins(price)));
        }
    }

    private void sell(Player p, Shop s, boolean stack) {
        if (s.sell() == null) {
            p.sendMessage(Component.text("This shop doesn't buy items.", NamedTextColor.RED));
            return;
        }
        boolean admin = s.owner().equals(ADMIN);
        int amount = stack ? s.item().mat().getMaxStackSize() : s.qty();
        if (count(p.getInventory().getStorageContents(), s.item()) < amount) {
            p.sendMessage(Component.text("You don't have enough of that item.", NamedTextColor.RED));
            return;
        }
        Inventory inv = null;
        if (!admin) {
            inv = ((Container) s.chestBlock().getState()).getInventory();
            if (capacity(inv.getStorageContents(), s.item()) < amount) {
                p.sendMessage(Component.text("Shop is full", NamedTextColor.RED));
                return;
            }
        }
        double price = Util.round(s.sell() * amount / s.qty());
        BalanceManager bm = plugin.getBalances();
        if (!admin && !bm.has(s.owner(), price)) {
            String on = Bukkit.getOfflinePlayer(s.owner()).getName();
            p.sendMessage(Component.text((on == null ? "The owner" : on) + " doesn't have sufficient funds", NamedTextColor.RED));
            return;
        }
        remove(p.getInventory(), 36, s.item(), amount);
        if (!admin) {
            inv.addItem(make(s.item(), amount));
            bm.withdraw(s.owner(), price);
        } // admin shop: items vanish, coins appear from nowhere
        bm.deposit(p.getUniqueId(), price);
        p.sendMessage(Component.text("You sold ", NamedTextColor.GRAY).append(itemName(s.item(), amount))
                .append(Component.text(" for ")).append(Util.coins(price)));
        if (admin) return;
        Player o = Bukkit.getPlayer(s.owner());
        if (o != null) {
            o.sendMessage(Component.text(p.getName() + " sold ", NamedTextColor.GRAY).append(itemName(s.item(), amount))
                    .append(Component.text(" to your shop for ")).append(Util.coins(price)));
        }
    }

    // ------------------------------------------------------------ admin shops

    private boolean isAdminSign(Block b) {
        if (!Tag.SIGNS.isTagged(b.getType()) || !(b.getState() instanceof Sign sg)) return false;
        String owner = sg.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        return ADMIN.toString().equals(owner);
    }

    private boolean isPlayerShopSign(Block b) {
        if (!Tag.SIGNS.isTagged(b.getType()) || !(b.getState() instanceof Sign sg)) return false;
        String owner = sg.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        return owner != null && !ADMIN.toString().equals(owner);
    }

    private static boolean isContainerType(Material t) {
        return t == Material.CHEST || t == Material.TRAPPED_CHEST || t == Material.BARREL;
    }

    private void rewax(Block b) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (b.getState() instanceof Sign sg) {
                sg.setWaxed(true);
                sg.update();
            }
        });
    }

    /** An op edited an admin shop sign: validate it, keep "Server" on line 1, lock the sign again. */
    private void handleAdminEdit(SignChangeEvent e) {
        Player p = e.getPlayer();
        Block b = e.getBlock();
        rewax(b);
        if (e.getSide() != Side.FRONT || !p.hasPermission("coins.admin")) {
            e.setCancelled(true);
            return;
        }
        Integer qty = parseQty(plain(e.line(1)));
        Double[] pr = parsePrices(plain(e.line(2)));
        ShopItem item = parseItem(plain(e.line(3)));
        if (qty == null || pr == null || item == null) {
            p.sendMessage(Component.text("Invalid admin shop sign, nothing changed. Line 2: amount, line 3: B 50 S 10, line 4: item.", NamedTextColor.RED));
            e.setCancelled(true);
            return;
        }
        e.line(0, Component.text(ADMIN_NAME));
        p.sendMessage(Component.text("Admin shop updated.", NamedTextColor.GRAY));
    }

    private void openEditor(Player p, Block signBlock) {
        if (!(signBlock.getState() instanceof Sign sg)) return;
        sg.setWaxed(false);
        sg.update();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (signBlock.getState() instanceof Sign fresh) p.openSign(fresh, Side.FRONT);
        });
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Players only.");
            return true;
        }
        if (!p.hasPermission("coins.admin")) {
            p.sendMessage(Component.text("You don't have permission.", NamedTextColor.RED));
            return true;
        }
        boolean remove = args.length > 0 && args[0].equalsIgnoreCase("remove");
        RayTraceResult r = p.rayTraceBlocks(6.0);
        Block hit = r == null ? null : r.getHitBlock();
        if (hit == null) {
            p.sendMessage(Component.text("Look at a chest or barrel.", NamedTextColor.RED));
            return true;
        }

        Block signBlock = null;
        Block chest = null;
        if (Tag.SIGNS.isTagged(hit.getType())) {
            if (isPlayerShopSign(hit)) {
                p.sendMessage(Component.text("That is a player shop.", NamedTextColor.RED));
                return true;
            }
            if (!isAdminSign(hit)) {
                p.sendMessage(Component.text("Look at a chest or barrel (or an admin shop sign).", NamedTextColor.RED));
                return true;
            }
            signBlock = hit;
        } else if (isContainerType(hit.getType())) {
            chest = hit;
            for (BlockFace f : new BlockFace[]{BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST}) {
                Block rel = chest.getRelative(f);
                if (rel.getBlockData() instanceof WallSign ws && ws.getFacing() == f) {
                    if (isAdminSign(rel)) { signBlock = rel; break; }
                    if (isPlayerShopSign(rel)) {
                        p.sendMessage(Component.text("That chest already has a player shop.", NamedTextColor.RED));
                        return true;
                    }
                }
            }
        } else {
            p.sendMessage(Component.text("Look at a chest or barrel.", NamedTextColor.RED));
            return true;
        }

        if (remove) {
            if (signBlock == null) {
                p.sendMessage(Component.text("No admin shop there.", NamedTextColor.RED));
                return true;
            }
            signBlock.setType(Material.AIR, false);
            p.sendMessage(Component.text("Admin shop removed.", NamedTextColor.GRAY));
            return true;
        }

        if (signBlock != null) { // existing admin shop: just open the editor
            openEditor(p, signBlock);
            return true;
        }

        // pick a free side of the chest for the sign
        BlockFace face = null;
        BlockFace clicked = r.getHitBlockFace();
        if (clicked != null && isHorizontal(clicked) && chest.getRelative(clicked).getType().isAir()) face = clicked;
        if (face == null) {
            BlockFace towardPlayer = p.getFacing().getOppositeFace();
            BlockFace[] order = {towardPlayer, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST};
            for (BlockFace f : order) {
                if (isHorizontal(f) && chest.getRelative(f).getType().isAir()) { face = f; break; }
            }
        }
        if (face == null) {
            p.sendMessage(Component.text("No free side to put the sign on.", NamedTextColor.RED));
            return true;
        }

        Block sb = chest.getRelative(face);
        sb.setType(Material.OAK_WALL_SIGN, false);
        WallSign wd = (WallSign) sb.getBlockData();
        wd.setFacing(face);
        sb.setBlockData(wd, false);
        Sign sg = (Sign) sb.getState();
        SignSide side = sg.getSide(Side.FRONT);
        side.line(0, Component.text(ADMIN_NAME));
        side.line(1, Component.text("1"));
        side.line(2, Component.text("B 10 S 5"));
        side.line(3, Component.text("Diamond"));
        sg.getPersistentDataContainer().set(ownerKey, PersistentDataType.STRING, ADMIN.toString());
        sg.setWaxed(false);
        sg.update();
        p.sendMessage(Component.text("Admin shop created. Edit the sign: line 2 amount, line 3 B <buy> S <sell>, line 4 item.", NamedTextColor.GRAY));
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (sb.getState() instanceof Sign fresh) p.openSign(fresh, Side.FRONT);
        });
        return true;
    }

    private static boolean isHorizontal(BlockFace f) {
        return f == BlockFace.NORTH || f == BlockFace.SOUTH || f == BlockFace.EAST || f == BlockFace.WEST;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1 && "remove".startsWith(args[0].toLowerCase(Locale.ROOT))) out.add("remove");
        return out;
    }
}
