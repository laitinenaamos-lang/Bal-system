package dev.coins;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class BalanceManager {
    private final CoinsPlugin plugin;
    private final File file;
    private final Map<UUID, Double> map = new HashMap<>();
    private boolean dirty;

    public BalanceManager(CoinsPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "balances.yml");
        load();
        Bukkit.getScheduler().runTaskTimer(plugin, this::save, 20L * 60, 20L * 60);
    }

    private void load() {
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        for (String k : y.getKeys(false)) {
            try {
                map.put(UUID.fromString(k), y.getDouble(k));
            } catch (IllegalArgumentException ignored) { }
        }
    }

    public synchronized void save() {
        if (!dirty) return;
        YamlConfiguration y = new YamlConfiguration();
        map.forEach((k, v) -> y.set(k.toString(), v));
        try {
            plugin.getDataFolder().mkdirs();
            y.save(file);
            dirty = false;
        } catch (IOException e) {
            plugin.getLogger().severe("Could not save balances: " + e.getMessage());
        }
    }

    public double get(UUID id) {
        return map.getOrDefault(id, plugin.getConfig().getDouble("starting-balance", 500));
    }

    public boolean has(UUID id, double amount) {
        return get(id) + 1e-9 >= amount;
    }

    public void set(UUID id, double value) {
        double old = get(id);
        double v = Util.round(Math.max(0, Math.min(value, Util.MAX)));
        map.put(id, v);
        dirty = true;
        plugin.onBalanceChanged(id, old, v);
    }

    public void deposit(UUID id, double amount) {
        set(id, get(id) + amount);
    }

    public boolean withdraw(UUID id, double amount) {
        if (!has(id, amount)) return false;
        set(id, get(id) - amount);
        return true;
    }
}
