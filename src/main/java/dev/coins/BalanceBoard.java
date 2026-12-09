package dev.coins;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Optional minimal sidebar ("Bal: x"). Disabled by default. */
public class BalanceBoard {
    private final CoinsPlugin plugin;
    private final Map<UUID, String> last = new HashMap<>();

    public BalanceBoard(CoinsPlugin plugin) {
        this.plugin = plugin;
    }

    public void update(UUID id) {
        Player p = Bukkit.getPlayer(id);
        if (p != null) update(p);
    }

    public void update(Player p) {
        if (!plugin.getConfig().getBoolean("scoreboard.enabled", false)) return;
        Scoreboard sb = p.getScoreboard();
        if (sb == Bukkit.getScoreboardManager().getMainScoreboard()) {
            sb = Bukkit.getScoreboardManager().getNewScoreboard();
            p.setScoreboard(sb);
        }
        Objective o = sb.getObjective("coins");
        if (o == null) {
            o = sb.registerNewObjective("coins", Criteria.DUMMY, Component.text("Coins", NamedTextColor.GOLD));
            o.setDisplaySlot(DisplaySlot.SIDEBAR);
        }
        String entry = "Bal: " + Util.fmt(plugin.getBalances().get(p.getUniqueId()));
        String old = last.get(p.getUniqueId());
        if (old != null && !old.equals(entry)) sb.resetScores(old);
        o.getScore(entry).setScore(1);
        last.put(p.getUniqueId(), entry);
    }
}
