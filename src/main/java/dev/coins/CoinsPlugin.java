package dev.coins;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.UUID;

public class CoinsPlugin extends JavaPlugin implements Listener {
    private static CoinsPlugin instance;
    private BalanceManager balances;
    private LockManager locks;
    private TradeManager trades;
    private ShopManager shops;
    private BalanceBoard board;

    public static CoinsPlugin getInstance() { return instance; }
    public BalanceManager getBalances() { return balances; }
    public LockManager getLocks() { return locks; }

    @Override
    public void onEnable() {
        instance = this;
        saveDefaultConfig();
        balances = new BalanceManager(this);
        board = new BalanceBoard(this);
        locks = new LockManager(this);
        trades = new TradeManager(this);
        shops = new ShopManager(this);

        PluginManager pm = getServer().getPluginManager();
        pm.registerEvents(this, this);
        pm.registerEvents(locks, this);
        pm.registerEvents(trades, this);
        pm.registerEvents(shops, this);

        EconomyCommands eco = new EconomyCommands(this);
        for (String c : List.of("pay", "bal", "eco", "adminpay")) bind(c, eco, eco);
        bind("trade", trades, trades);
        bind("adminshop", shops, shops);
        bind("givekey", locks, locks);
        bind("key", locks, locks);

        for (Player p : Bukkit.getOnlinePlayers()) board.update(p);
    }

    @Override
    public void onDisable() {
        if (balances != null) balances.save();
        if (locks != null) locks.save();
        if (trades != null) trades.shutdown();
    }

    private void bind(String name, CommandExecutor ex, TabCompleter tc) {
        PluginCommand pc = getCommand(name);
        if (pc == null) return;
        pc.setExecutor(ex);
        pc.setTabCompleter(tc);
    }

    void onBalanceChanged(UUID id, double old, double now) {
        new BalanceChangeEvent(id, old, now).callEvent();
        if (board != null) board.update(id);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        board.update(e.getPlayer());
    }
}
