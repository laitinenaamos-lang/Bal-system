package dev.coins;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalDouble;

public class EconomyCommands implements CommandExecutor, TabCompleter {
    private final CoinsPlugin plugin;

    public EconomyCommands(CoinsPlugin plugin) {
        this.plugin = plugin;
    }

    static OfflinePlayer resolve(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) return online;
        return Bukkit.getOfflinePlayerIfCached(name);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        switch (cmd.getName().toLowerCase(Locale.ROOT)) {
            case "pay" -> pay(sender, args);
            case "bal" -> bal(sender, args);
            case "eco" -> eco(sender, args);
            case "adminpay" -> adminpay(sender, args);
            default -> { }
        }
        return true;
    }

    private void pay(CommandSender sender, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Players only.");
            return;
        }
        if (args.length < 2) {
            p.sendMessage(Component.text("Usage: /pay <player> <amount>", NamedTextColor.RED));
            return;
        }
        OfflinePlayer target = resolve(args[0]);
        if (target == null) {
            p.sendMessage(Component.text("Player not found.", NamedTextColor.RED));
            return;
        }
        if (target.getUniqueId().equals(p.getUniqueId())) {
            p.sendMessage(Component.text("You can't pay yourself.", NamedTextColor.RED));
            return;
        }
        OptionalDouble amt = Util.parse(args[1]);
        if (amt.isEmpty() || amt.getAsDouble() < 0.1D) {
            p.sendMessage(Component.text("Enter an amount of at least 0.1 (you can use k, m, b).", NamedTextColor.RED));
            return;
        }
        double amount = amt.getAsDouble();
        BalanceManager bm = plugin.getBalances();
        if (!bm.withdraw(p.getUniqueId(), amount)) {
            p.sendMessage(Component.text("You don't have enough coins.", NamedTextColor.RED));
            return;
        }
        bm.deposit(target.getUniqueId(), amount);
        String name = target.getName() == null ? args[0] : target.getName();
        p.sendMessage(Component.text("You paid " + name + " ", NamedTextColor.GRAY).append(Util.coins(amount)));
        Player online = target.getPlayer();
        if (online != null) {
            online.sendMessage(Component.text(p.getName() + " paid you ", NamedTextColor.GRAY).append(Util.coins(amount)));
        }
    }

    /** Creates coins out of thin air and gives them to a player. */
    private void adminpay(CommandSender sender, String[] args) {
        if (!sender.hasPermission("coins.admin")) {
            sender.sendMessage(Component.text("You don't have permission.", NamedTextColor.RED));
            return;
        }
        if (args.length < 2) {
            sender.sendMessage(Component.text("Usage: /adminpay <player> <amount>", NamedTextColor.RED));
            return;
        }
        OfflinePlayer target = resolve(args[0]);
        if (target == null) {
            sender.sendMessage(Component.text("Player not found.", NamedTextColor.RED));
            return;
        }
        OptionalDouble amt = Util.parse(args[1]);
        if (amt.isEmpty() || amt.getAsDouble() < 0.1D) {
            sender.sendMessage(Component.text("Enter an amount of at least 0.1 (you can use k, m, b).", NamedTextColor.RED));
            return;
        }
        double amount = amt.getAsDouble();
        plugin.getBalances().deposit(target.getUniqueId(), amount);
        String name = target.getName() == null ? args[0] : target.getName();
        sender.sendMessage(Component.text("You gave " + name + " ", NamedTextColor.GRAY).append(Util.coins(amount)));
        Player online = target.getPlayer();
        if (online != null && !online.equals(sender)) {
            online.sendMessage(Component.text("You received ", NamedTextColor.GRAY).append(Util.coins(amount)));
        }
    }

    private void bal(CommandSender sender, String[] args) {
        OfflinePlayer target;
        if (args.length > 0) {
            target = resolve(args[0]);
            if (target == null) {
                sender.sendMessage(Component.text("Player not found.", NamedTextColor.RED));
                return;
            }
        } else if (sender instanceof Player p) {
            target = p;
        } else {
            sender.sendMessage("Usage: /bal <player>");
            return;
        }
        String who = (args.length > 0 && target.getName() != null) ? target.getName() + "'s " : "";
        sender.sendMessage(Component.text(who + "Bal: ", NamedTextColor.GRAY)
                .append(Util.coins(plugin.getBalances().get(target.getUniqueId()))));
    }

    private void eco(CommandSender sender, String[] args) {
        if (!sender.hasPermission("coins.admin")) return;
        if (args.length < 3) {
            sender.sendMessage(Component.text("Usage: /eco <give|take|set> <player> <amount>", NamedTextColor.RED));
            return;
        }
        OfflinePlayer t = resolve(args[1]);
        OptionalDouble amt = Util.parse(args[2]);
        if (t == null || amt.isEmpty()) {
            sender.sendMessage(Component.text("Invalid player or amount.", NamedTextColor.RED));
            return;
        }
        BalanceManager bm = plugin.getBalances();
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "give" -> bm.deposit(t.getUniqueId(), amt.getAsDouble());
            case "take" -> bm.set(t.getUniqueId(), bm.get(t.getUniqueId()) - amt.getAsDouble());
            case "set" -> bm.set(t.getUniqueId(), amt.getAsDouble());
            default -> {
                sender.sendMessage(Component.text("Usage: /eco <give|take|set> <player> <amount>", NamedTextColor.RED));
                return;
            }
        }
        sender.sendMessage(Component.text("New balance: ", NamedTextColor.GRAY).append(Util.coins(bm.get(t.getUniqueId()))));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
        List<String> out = new ArrayList<>();
        String name = cmd.getName().toLowerCase(Locale.ROOT);
        int playerArg = name.equals("eco") ? 1 : 0;
        if (name.equals("eco") && args.length == 1) {
            for (String s : List.of("give", "take", "set")) if (s.startsWith(args[0].toLowerCase(Locale.ROOT))) out.add(s);
        } else if (args.length == playerArg + 1 && !(name.equals("bal") && args.length > 1)) {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.getName().toLowerCase(Locale.ROOT).startsWith(args[playerArg].toLowerCase(Locale.ROOT))) out.add(p.getName());
            }
        }
        return out;
    }
}
