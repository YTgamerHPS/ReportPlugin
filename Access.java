package dev.ytgamerhps.report;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/** access.yml: which LuckPerms groups / players may use which command. */
final class Access {
    static final List<String> KEYS = List.of("gui", "replay", "delete", "deny", "allow", "help", "reload", "notify");

    private static final String HEADER =
            "# ======================================================================\n"
            + "#  access.yml  -  who can use which Report command\n"
            + "#  groups  = LuckPerms group names (everyone in that group gets the command)\n"
            + "#  players = player names (only these players get the command)\n"
            + "#  []      = nobody\n"
            + "#  When you run  /lp user <name> permission set report.<command> true  the name is\n"
            + "#  added here automatically (and removed again when the permission is removed).\n"
            + "#  Commands: gui, replay, delete, deny, allow, help, reload, notify\n"
            + "#  After editing by hand use /report reload\n"
            + "# ======================================================================\n";

    private final ReportPlugin plugin;
    private final File file;
    private final Map<String, List<String>> groups = new HashMap<>();
    private final Map<String, List<String>> players = new HashMap<>();

    Access(ReportPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "access.yml");
    }

    void load() {
        if (!file.exists()) {
            plugin.saveResource("access.yml", false);
        }
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        groups.clear();
        players.clear();
        for (String k : KEYS) {
            groups.put(k, new ArrayList<>(y.getStringList(k + ".groups")));
            players.put(k, new ArrayList<>(y.getStringList(k + ".players")));
        }
    }

    void save() {
        YamlConfiguration y = new YamlConfiguration();
        for (String k : KEYS) {
            y.set(k + ".groups", groups.get(k));
            y.set(k + ".players", players.get(k));
        }
        try {
            plugin.getDataFolder().mkdirs();
            Files.writeString(file.toPath(), HEADER + y.saveToString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not save access.yml: " + e.getMessage());
        }
    }

    boolean can(CommandSender s, String key) {
        if (!(s instanceof Player)) {
            return true;   // console
        }
        Player p = (Player) s;
        if (plugin.getConfig().getBoolean("op-bypass", false) && p.isOp()) {
            return true;
        }
        if (p.hasPermission("report." + key)) {
            return true;
        }
        for (String n : players.getOrDefault(key, List.of())) {
            if (n.equalsIgnoreCase(p.getName())) {
                return true;
            }
        }
        for (String g : groups.getOrDefault(key, List.of())) {
            if (p.hasPermission("group." + g.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /** Used by the LuckPerms hook: add or remove a player name under a command. */
    void setPlayer(String key, String name, boolean add) {
        List<String> list = players.get(key);
        if (list == null) {
            return;
        }
        boolean has = false;
        for (String n : list) {
            if (n.equalsIgnoreCase(name)) {
                has = true;
                break;
            }
        }
        if (add && !has) {
            list.add(name);
            save();
        } else if (!add && has) {
            list.removeIf(n -> n.equalsIgnoreCase(name));
            save();
        }
    }
}
