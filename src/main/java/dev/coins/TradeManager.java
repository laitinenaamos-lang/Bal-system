package dev.coins;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MenuType;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.view.AnvilView;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;

public class TradeManager implements Listener, CommandExecutor, TabCompleter {
    // bottom row layout (see reference image)
    static final int PAPER_ME = 45, EXIT_ME = 46, ANVIL_ME = 47, READY_ME = 48, FILL_MID = 49,
            READY_OTHER = 50, ANVIL_OTHER = 51, EXIT_OTHER = 52, PAPER_OTHER = 53;
    static final int[] OWN = new int[16];

    static {
        int n = 0;
        for (int r = 0; r < 4; r++) for (int c = 0; c < 4; c++) OWN[n++] = r * 9 + c;
    }

    static boolean isOwn(int s) { return s >= 0 && s < 36 && (s % 9) < 4; }
    static int mirror(int s) { return (s / 9) * 9 + 8 - (s % 9); }

    record Request(UUID from, long time) {}

    static final class Session {
        final Player[] pl = new Player[2];
        final Inventory[] inv = new Inventory[2];
        final double[] money = new double[2];
        final boolean[] ready = new boolean[2];
        final ItemStack[][] snap = new ItemStack[2][16];
        int countdown = -1;
        BukkitTask task;
        boolean ended;
        boolean syncQueued;

        int idx(Player p) { return pl[0].getUniqueId().equals(p.getUniqueId()) ? 0 : 1; }
    }

    static final class TradeHolder implements InventoryHolder {
        final Session s;
        final int idx;
        Inventory inv;

        TradeHolder(Session s, int idx) { this.s = s; this.idx = idx; }

        @Override public Inventory getInventory() { return inv; }
    }

    private final CoinsPlugin plugin;
    private final Map<UUID, Request> requests = new HashMap<>();
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Map<UUID, Session> anvils = new HashMap<>();

    public TradeManager(CoinsPlugin plugin) {
        this.plugin = plugin;
    }

    public void shutdown() {
        for (Session s : new HashSet<>(sessions.values())) cancel(s, null);
    }

    // ------------------------------------------------------------------ items

    private static Component name(String t, TextColor c, boolean bold) {
        Component comp = Component.text(t, c).decoration(TextDecoration.ITALIC, false);
        return bold ? comp.decoration(TextDecoration.BOLD, true) : comp;
    }

    private static ItemStack item(Material m, Component n, int amount) {
        ItemStack i = new ItemStack(m, amount);
        ItemMeta meta = i.getItemMeta();
        meta.displayName(n);
        i.setItemMeta(meta);
        return i;
    }

    private static ItemStack filler() {
        return item(Material.BLACK_STAINED_GLASS_PANE, Component.text(" "), 1);
    }

    private static ItemStack paper(double money) {
        ItemStack i = item(Material.PAPER, name(Util.fmt(money) + "$", NamedTextColor.WHITE, false), 1);
        if (money > 0) {
            ItemMeta m = i.getItemMeta();
            m.setEnchantmentGlintOverride(true);
            i.setItemMeta(m);
        }
        return i;
    }

    private static ItemStack amountPaper(double money) {
        return paper(money);
    }

    private ItemStack pane(Session s, int idx) {
        if (!s.ready[idx]) return item(Material.GREEN_STAINED_GLASS_PANE, name("Ready", NamedTextColor.GREEN, false), 1);
        int amount = (s.ready[0] && s.ready[1] && s.countdown >= 1) ? s.countdown : 1;
        return item(Material.RED_STAINED_GLASS_PANE, name("Cancel", NamedTextColor.RED, false), amount);
    }

    private void layout(Inventory inv) {
        for (int r = 0; r < 4; r++) inv.setItem(r * 9 + 4, filler());
        for (int c = 0; c < 9; c++) inv.setItem(36 + c, filler());
        inv.setItem(EXIT_ME, item(Material.BARRIER, name("Exit", NamedTextColor.RED, true), 1));
        inv.setItem(EXIT_OTHER, item(Material.BARRIER, name("Exit", NamedTextColor.RED, true), 1));
        inv.setItem(ANVIL_ME, item(Material.ANVIL, name("Ammount", NamedTextColor.WHITE, false), 1));
        inv.setItem(ANVIL_OTHER, item(Material.ANVIL, name("Ammount", NamedTextColor.WHITE, false), 1));
        inv.setItem(FILL_MID, filler());
    }

    private void refresh(Session s) {
        for (int i = 0; i < 2; i++) {
            int o = 1 - i;
            Inventory inv = s.inv[i];
            inv.setItem(PAPER_ME, paper(s.money[i]));
            inv.setItem(PAPER_OTHER, paper(s.money[o]));
            inv.setItem(READY_ME, pane(s, i));
            inv.setItem(READY_OTHER, pane(s, o));
            for (int slot : OWN) {
                ItemStack it = s.inv[o].getItem(slot);
                inv.setItem(mirror(slot), it == null ? null : it.clone());
            }
        }
    }

    private ItemStack[] readOwn(Inventory inv) {
        ItemStack[] r = new ItemStack[16];
        for (int k = 0; k < 16; k++) {
            ItemStack it = inv.getItem(OWN[k]);
            r[k] = (it == null || it.getType().isAir()) ? null : it.clone();
        }
        return r;
    }

    private List<ItemStack> take(Inventory inv) {
        List<ItemStack> l = new ArrayList<>();
        for (int slot : OWN) {
            ItemStack it = inv.getItem(slot);
            if (it != null && !it.getType().isAir()) {
                l.add(it.clone());
                inv.setItem(slot, null);
            }
        }
        return l;
    }

    private void give(Player p, List<ItemStack> items) {
        for (ItemStack it : items) {
            for (ItemStack left : p.getInventory().addItem(it).values()) {
                p.getWorld().dropItemNaturally(p.getLocation(), left);
            }
        }
    }

    private int addToOwn(Inventory inv, ItemStack stack) {
        int left = stack.getAmount();
        int max = stack.getMaxStackSize();
        for (int slot : OWN) {
            if (left <= 0) break;
            ItemStack ex = inv.getItem(slot);
            if (ex != null && !ex.getType().isAir() && ex.isSimilar(stack) && ex.getAmount() < max) {
                int add = Math.min(left, max - ex.getAmount());
                ex.setAmount(ex.getAmount() + add);
                inv.setItem(slot, ex);
                left -= add;
            }
        }
        for (int slot : OWN) {
            if (left <= 0) break;
            ItemStack ex = inv.getItem(slot);
            if (ex == null || ex.getType().isAir()) {
                int add = Math.min(left, max);
                ItemStack c = stack.clone();
                c.setAmount(add);
                inv.setItem(slot, c);
                left -= add;
            }
        }
        return left;
    }

    // --------------------------------------------------------------- commands

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Players only.");
            return true;
        }
        if (args.length == 0) {
            p.sendMessage(Component.text("Usage: /trade <player> | /trade accept | /trade deny", NamedTextColor.RED));
            return true;
        }
        if (args[0].equalsIgnoreCase("accept")) {
            Request r = requests.get(p.getUniqueId());
            Player from = r == null ? null : Bukkit.getPlayer(r.from());
            if (r == null || from == null || System.currentTimeMillis() - r.time() > 60_000) {
                p.sendMessage(Component.text("You have no pending trade request.", NamedTextColor.RED));
                return true;
            }
            start(from, p);
            return true;
        }
        if (args[0].equalsIgnoreCase("deny")) {
            if (requests.remove(p.getUniqueId()) != null) p.sendMessage(Component.text("Trade request denied.", NamedTextColor.GRAY));
            return true;
        }
        Player t = Bukkit.getPlayerExact(args[0]);
        if (t == null) {
            p.sendMessage(Component.text("Player not found.", NamedTextColor.RED));
            return true;
        }
        if (t.equals(p)) {
            p.sendMessage(Component.text("You can't trade with yourself.", NamedTextColor.RED));
            return true;
        }
        if (sessions.containsKey(p.getUniqueId()) || sessions.containsKey(t.getUniqueId())) {
            p.sendMessage(Component.text("One of you is already trading.", NamedTextColor.RED));
            return true;
        }
        Request in = requests.get(p.getUniqueId());
        if (in != null && in.from().equals(t.getUniqueId()) && System.currentTimeMillis() - in.time() <= 60_000) {
            start(t, p);
            return true;
        }
        requests.put(t.getUniqueId(), new Request(p.getUniqueId(), System.currentTimeMillis()));
        p.sendMessage(Component.text("Trade request sent to " + t.getName() + ".", NamedTextColor.GRAY));
        t.sendMessage(Component.text(p.getName() + " wants to trade with you. ", NamedTextColor.GRAY)
                .append(Component.text("[Accept]", NamedTextColor.GREEN, TextDecoration.BOLD)
                        .clickEvent(ClickEvent.runCommand("/trade accept"))));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            String a = args[0].toLowerCase(Locale.ROOT);
            for (String s : List.of("accept", "deny")) if (s.startsWith(a)) out.add(s);
            for (Player p : Bukkit.getOnlinePlayers()) if (p.getName().toLowerCase(Locale.ROOT).startsWith(a)) out.add(p.getName());
        }
        return out;
    }

    private void start(Player a, Player b) {
        requests.remove(a.getUniqueId());
        requests.remove(b.getUniqueId());
        if (sessions.containsKey(a.getUniqueId()) || sessions.containsKey(b.getUniqueId())) return;
        Session s = new Session();
        s.pl[0] = a;
        s.pl[1] = b;
        for (int i = 0; i < 2; i++) {
            TradeHolder h = new TradeHolder(s, i);
            Inventory inv = Bukkit.createInventory(h, 54, Component.text("Trade with " + s.pl[1 - i].getName()));
            h.inv = inv;
            s.inv[i] = inv;
            layout(inv);
        }
        sessions.put(a.getUniqueId(), s);
        sessions.put(b.getUniqueId(), s);
        refresh(s);
        a.openInventory(s.inv[0]);
        b.openInventory(s.inv[1]);
    }

    // ---------------------------------------------------------------- clicks

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        Inventory top = e.getView().getTopInventory();
        if (top.getHolder(false) instanceof TradeHolder th) {
            tradeClick(e, p, th);
            return;
        }
        Session as = anvils.get(p.getUniqueId());
        if (as != null && top.getType() == InventoryType.ANVIL) anvilClick(e, p, as);
    }

    private void tradeClick(InventoryClickEvent e, Player p, TradeHolder th) {
        Session s = th.s;
        int idx = th.idx;
        if (s.ended) {
            e.setCancelled(true);
            return;
        }
        Inventory top = e.getView().getTopInventory();
        InventoryAction a = e.getAction();
        if (a == InventoryAction.COLLECT_TO_CURSOR || e.getClick() == ClickType.DOUBLE_CLICK) {
            e.setCancelled(true);
            return;
        }
        int raw = e.getRawSlot();
        if (e.getClickedInventory() == top) {
            if (isOwn(raw)) {
                if (a == InventoryAction.CLONE_STACK) {
                    e.setCancelled(true);
                    return;
                }
                scheduleSync(s);
                return;
            }
            e.setCancelled(true);
            if (raw == READY_ME) toggleReady(s, idx);
            else if (raw == ANVIL_ME) openAmount(s, idx);
            else if (raw == EXIT_ME) cancel(s, null);
            return;
        }
        if (a == InventoryAction.MOVE_TO_OTHER_INVENTORY) {
            e.setCancelled(true);
            ItemStack cur = e.getCurrentItem();
            if (cur == null || cur.getType().isAir()) return;
            int left = addToOwn(s.inv[idx], cur);
            if (left <= 0) {
                e.setCurrentItem(null);
            } else {
                ItemStack r = cur.clone();
                r.setAmount(left);
                e.setCurrentItem(r);
            }
            scheduleSync(s);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (top.getHolder(false) instanceof TradeHolder th) {
            for (int raw : e.getRawSlots()) {
                if (raw < 54 && !isOwn(raw)) {
                    e.setCancelled(true);
                    return;
                }
            }
            scheduleSync(th.s);
        } else if (e.getWhoClicked() instanceof Player p && anvils.containsKey(p.getUniqueId())) {
            e.setCancelled(true);
        }
    }

    private void scheduleSync(Session s) {
        if (s.syncQueued) return;
        s.syncQueued = true;
        Bukkit.getScheduler().runTask(plugin, () -> sync(s));
    }

    private void sync(Session s) {
        s.syncQueued = false;
        if (s.ended) return;
        boolean changed = false;
        for (int i = 0; i < 2; i++) {
            ItemStack[] cur = readOwn(s.inv[i]);
            if (!Arrays.equals(cur, s.snap[i])) {
                s.snap[i] = cur;
                changed = true;
            }
        }
        if (changed) resetReady(s);
        refresh(s);
    }

    // ------------------------------------------------------- ready / countdown

    private void stopCountdown(Session s) {
        if (s.task != null) {
            s.task.cancel();
            s.task = null;
        }
        s.countdown = -1;
    }

    private void resetReady(Session s) {
        stopCountdown(s);
        s.ready[0] = false;
        s.ready[1] = false;
        refresh(s);
    }

    private void toggleReady(Session s, int idx) {
        Player p = s.pl[idx];
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 1f, 1f);
        if (s.ready[idx]) {
            s.ready[idx] = false;
            stopCountdown(s);
        } else {
            s.ready[idx] = true;
            if (s.ready[0] && s.ready[1]) startCountdown(s);
        }
        refresh(s);
    }

    private void note(Session s, float pitch) {
        for (Player p : s.pl) p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_HARP, 1f, pitch);
    }

    private void startCountdown(Session s) {
        s.countdown = 6;
        note(s, 1.0f);
        s.task = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (s.ended) return;
            s.countdown--;
            if (s.countdown >= 1) {
                note(s, 1.0f);
                refresh(s);
            } else {
                if (s.task != null) s.task.cancel();
                s.task = null;
                note(s, 2.0f);
                complete(s);
            }
        }, 20L, 20L);
    }

    // ----------------------------------------------------------- amount anvil

    private void openAmount(Session s, int idx) {
        Player p = s.pl[idx];
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (s.ended || !p.isOnline()) return;
            AnvilView view = MenuType.ANVIL.create(p, Component.text("Submit amount"));
            anvils.put(p.getUniqueId(), s);
            p.openInventory(view);
            view.getTopInventory().setItem(0, amountPaper(s.money[idx]));
        });
    }

    @EventHandler
    public void onPrepare(PrepareAnvilEvent e) {
        if (!(e.getView().getPlayer() instanceof Player p) || !anvils.containsKey(p.getUniqueId())) return;
        AnvilView v = e.getView();
        OptionalDouble d = Util.parse(v.getRenameText());
        if (d.isEmpty()) {
            e.setResult(null);
            return;
        }
        e.setResult(amountPaper(d.getAsDouble()));
        v.setRepairCost(0);
    }

    private void anvilClick(InventoryClickEvent e, Player p, Session as) {
        e.setCancelled(true);
        if (e.getClickedInventory() != e.getView().getTopInventory() || e.getRawSlot() != 2) return;
        if (as.ended || !(e.getView() instanceof AnvilView v)) return;
        ItemStack res = e.getCurrentItem();
        if (res == null || res.getType().isAir()) return;
        OptionalDouble d = Util.parse(v.getRenameText());
        if (d.isEmpty()) return;
        double amt = d.getAsDouble();
        if (!plugin.getBalances().has(p.getUniqueId(), amt)) {
            p.sendMessage(Component.text("You don't have that many coins.", NamedTextColor.RED));
            return;
        }
        int idx = as.idx(p);
        as.money[idx] = amt;
        p.playSound(p.getLocation(), Sound.BLOCK_ANVIL_USE, 1f, 1f);
        resetReady(as);
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!as.ended && p.isOnline()) p.openInventory(as.inv[idx]);
        });
    }

    // -------------------------------------------------------------- finishing

    private List<Component> summarize(List<ItemStack> items, boolean plus) {
        TextColor c = plus ? NamedTextColor.GREEN : NamedTextColor.RED;
        Map<ItemStack, Integer> m = new LinkedHashMap<>();
        for (ItemStack it : items) m.merge(it.asOne(), it.getAmount(), Integer::sum);
        List<Component> out = new ArrayList<>();
        for (Map.Entry<ItemStack, Integer> en : m.entrySet()) {
            out.add(Component.text((plus ? "+" : "-") + en.getValue() + "x ", c)
                    .append(en.getKey().effectiveName().color(c)));
        }
        return out;
    }

    private void complete(Session s) {
        if (s.ended) return;
        for (int i = 0; i < 2; i++) {
            if (!plugin.getBalances().has(s.pl[i].getUniqueId(), s.money[i])) {
                for (Player p : s.pl) p.sendMessage(Component.text(s.pl[i].getName() + " doesn't have enough coins. Trade cancelled.", NamedTextColor.RED));
                cancel(s, null);
                return;
            }
        }
        s.ended = true;
        stopCountdown(s);
        List<List<ItemStack>> items = new ArrayList<>();
        for (int i = 0; i < 2; i++) items.add(take(s.inv[i]));
        BalanceManager bm = plugin.getBalances();
        for (int i = 0; i < 2; i++) if (s.money[i] > 0) bm.withdraw(s.pl[i].getUniqueId(), s.money[i]);
        for (int i = 0; i < 2; i++) if (s.money[i] > 0) bm.deposit(s.pl[1 - i].getUniqueId(), s.money[i]);
        for (int i = 0; i < 2; i++) give(s.pl[1 - i], items.get(i));
        for (int i = 0; i < 2; i++) {
            int o = 1 - i;
            Player p = s.pl[i];
            for (Component c : summarize(items.get(i), false)) p.sendMessage(c);
            if (s.money[i] > 0) p.sendMessage(Component.text("-" + Util.fmt(s.money[i]) + " coins", NamedTextColor.RED));
            for (Component c : summarize(items.get(o), true)) p.sendMessage(c);
            if (s.money[o] > 0) p.sendMessage(Component.text("+" + Util.fmt(s.money[o]) + " coins", NamedTextColor.GREEN));
        }
        finish(s, null);
    }

    /** Cancels the trade and returns everything. {@code initiator} is a player whose GUI is already closing. */
    private void cancel(Session s, Player initiator) {
        if (s.ended) return;
        s.ended = true;
        stopCountdown(s);
        for (int i = 0; i < 2; i++) {
            Player p = s.pl[i];
            give(p, take(s.inv[i]));
            p.sendMessage(Component.text("Trade cancelled.", NamedTextColor.GRAY));
        }
        finish(s, initiator);
    }

    private void finish(Session s, Player initiator) {
        for (int i = 0; i < 2; i++) {
            Player p = s.pl[i];
            sessions.remove(p.getUniqueId());
            s.inv[i].clear();
            if (p.isOnline() && p != initiator) p.closeInventory();
        }
    }

    // ----------------------------------------------------------- close / quit

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (!(e.getPlayer() instanceof Player p)) return;
        InventoryCloseEvent.Reason reason = e.getReason();
        if (e.getInventory().getHolder(false) instanceof TradeHolder th) {
            if (th.s.ended || reason == InventoryCloseEvent.Reason.OPEN_NEW) return;
            cancel(th.s, p);
            return;
        }
        if (e.getInventory().getType() == InventoryType.ANVIL && anvils.containsKey(p.getUniqueId())) {
            Session as = anvils.remove(p.getUniqueId());
            e.getInventory().clear();
            if (as.ended || reason == InventoryCloseEvent.Reason.OPEN_NEW) return;
            if (reason == InventoryCloseEvent.Reason.PLAYER) {
                int idx = as.idx(p);
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!as.ended && p.isOnline()) p.openInventory(as.inv[idx]);
                });
            } else {
                cancel(as, p);
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        requests.remove(p.getUniqueId());
        Session s = sessions.get(p.getUniqueId());
        if (s != null) cancel(s, p);
    }
}
