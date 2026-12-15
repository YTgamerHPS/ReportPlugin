package dev.ytgamerhps.report;

import java.io.File;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.destroystokyo.paper.profile.ProfileProperty;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

public final class ReportPlugin extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {

    static final MiniMessage MM = MiniMessage.miniMessage();

    private Store store;
    private Access access;
    private Recorder recorder;
    private Gui gui;
    private final Map<UUID, ReplaySession> sessions = new HashMap<>();
    private final Map<String, Long> cooldowns = new HashMap<>();
    private DateTimeFormatter dateFmt = DateTimeFormatter.ofPattern("dd MMM yyyy").withZone(ZoneId.systemDefault());
    private DateTimeFormatter timeFmt = DateTimeFormatter.ofPattern("hh:mm:ss a").withZone(ZoneId.systemDefault());
    private BukkitTask skinTask;

    Store store() { return store; }
    Access access() { return access; }
    Recorder recorder() { return recorder; }
    Gui gui() { return gui; }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        access = new Access(this);
        access.load();
        store = new Store(this);
        store.load();
        recorder = new Recorder(this);
        gui = new Gui(this);
        applyConfig();

        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(recorder, this);
        getServer().getPluginManager().registerEvents(gui, this);
        recorder.start();

        if (getServer().getPluginManager().getPlugin("LuckPerms") != null) {
            try {
                new LpHook(this);
                getLogger().info("LuckPerms hooked: report.<command> permissions are copied into access.yml.");
            } catch (Throwable t) {
                getLogger().warning("Could not hook LuckPerms: " + t.getMessage());
            }
        }
        getCommand("report").setExecutor(this);
        getCommand("report").setTabCompleter(this);
        getCommand("reports").setExecutor(this);
        getCommand("reports").setTabCompleter(this);
    }

    @Override
    public void onDisable() {
        stopAllSessions();
        if (recorder != null) {
            recorder.stop();
        }
        if (store != null) {
            store.save();
        }
    }

    // ------------------------------------------------------------------ config / helpers

    void applyConfig() {
        reloadConfig();
        ZoneId zone = ZoneId.systemDefault();
        try {
            zone = ZoneId.of(getConfig().getString("time-zone", "Asia/Kolkata"));
        } catch (Exception ignored) {
            // keep system zone
        }
        try {
            dateFmt = DateTimeFormatter.ofPattern(getConfig().getString("date-format", "dd MMM yyyy")).withZone(zone);
            timeFmt = DateTimeFormatter.ofPattern(getConfig().getString("time-format", "hh:mm:ss a")).withZone(zone);
        } catch (Exception e) {
            getLogger().warning("Bad date-format or time-format in config.yml");
        }
        recorder.reconfigure();
        store.purgeOld(getConfig().getInt("storage.retention-days", 0));
        if (skinTask != null) {
            skinTask.cancel();
        }
        long every = Math.max(5, getConfig().getInt("skin.refresh-seconds", 30)) * 20L;
        skinTask = getServer().getScheduler().runTaskTimer(this, this::refreshOnlineSkins, every, every);
    }

    String fmt(String s, String... kv) {
        for (int i = 0; i + 1 < kv.length; i += 2) {
            s = s.replace(kv[i], kv[i + 1]);
        }
        return s;
    }

    Component comp(String s) {
        return MM.deserialize(s);
    }

    /** Escape text written by players so it can never become MiniMessage tags (clicks etc). */
    String esc(String s) {
        return MM.escapeTags(s == null ? "" : s);
    }

    String msg(String key) {
        return getConfig().getString(key, key).replace("%prefix%", getConfig().getString("messages.prefix", ""));
    }

    void send(CommandSender to, String key, String... kv) {
        to.sendMessage(comp(fmt(msg(key), kv)));
    }

    String date(long ms) {
        return dateFmt.format(Instant.ofEpochMilli(ms));
    }

    String time(long ms) {
        return timeFmt.format(Instant.ofEpochMilli(ms));
    }

    String statusText(String status) {
        if ("FAIR".equalsIgnoreCase(status)) {
            return msg("status.fair");
        }
        if ("UNFAIR".equalsIgnoreCase(status)) {
            return msg("status.unfair");
        }
        return msg("status.review");
    }

    /** {value, signature} of the skin the player wears right now (works with SkinsRestorer). */
    static String[] textures(Player p) {
        try {
            for (ProfileProperty pp : p.getPlayerProfile().getProperties()) {
                if (pp.getName().equals("textures")) {
                    return new String[]{pp.getValue(), pp.getSignature() == null ? "" : pp.getSignature()};
                }
            }
        } catch (Exception ignored) {
            // no profile
        }
        return null;
    }

    void refreshSkin(Player p) {
        PlayerEntry pe = store.players.get(p.getUniqueId());
        if (pe == null) {
            return;
        }
        String[] sk = textures(p);
        boolean changed = !p.getName().equals(pe.name);
        pe.name = p.getName();
        if (sk != null && (!sk[0].equals(pe.skinValue) || !sk[1].equals(pe.skinSig))) {
            pe.skinValue = sk[0];
            pe.skinSig = sk[1];
            changed = true;
        }
        if (changed) {
            store.save();
        }
    }

    void refreshOnlineSkins() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            refreshSkin(p);
        }
    }

    // ------------------------------------------------------------------ replay sessions

    boolean inReplay(Player p) {
        return sessions.containsKey(p.getUniqueId());
    }

    ReplaySession session(Player p) {
        return sessions.get(p.getUniqueId());
    }

    void sessionEnded(Player p) {
        sessions.remove(p.getUniqueId());
    }

    void stopSession(Player p) {
        ReplaySession s = sessions.get(p.getUniqueId());
        if (s != null) {
            s.stop(true);
        }
    }

    void stopAllSessions() {
        for (ReplaySession s : new ArrayList<>(sessions.values())) {
            s.stop(true);
        }
        sessions.clear();
    }

    void startReplay(Player staff, ReportEntry re) {
        File f = store.replayFile(re.id);
        if (!f.exists()) {
            send(staff, "messages.replay-missing");
            return;
        }
        stopSession(staff);
        send(staff, "messages.replay-loading");
        getServer().getScheduler().runTaskAsynchronously(this, () -> {
            ReplayData loaded = null;
            try {
                loaded = Codec.read(f);
            } catch (Exception e) {
                getLogger().warning("Could not read replay " + re.id + ": " + e.getMessage());
            }
            final ReplayData data = loaded;
            getServer().getScheduler().runTask(this, () -> {
                if (!staff.isOnline()) {
                    return;
                }
                if (data == null) {
                    send(staff, "messages.replay-missing");
                    return;
                }
                ReplaySession s = new ReplaySession(this, staff, data, re);
                sessions.put(staff.getUniqueId(), s);
                if (!s.start()) {
                    sessions.remove(staff.getUniqueId());
                    send(staff, "messages.replay-missing");
                }
            });
        });
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        refreshSkin(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        stopSession(e.getPlayer());
    }

    // ------------------------------------------------------------------ commands

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (cmd.getName().equalsIgnoreCase("reports")) {
            if (!(s instanceof Player)) {
                s.sendMessage("Only players can open the menu.");
                return true;
            }
            if (!access.can(s, "gui")) {
                send(s, "messages.no-permission");
                return true;
            }
            gui.openMain((Player) s, 0);
            return true;
        }
        if (a.length == 0) {
            send(s, "messages.usage");
            return true;
        }
        switch (a[0].toLowerCase(Locale.ROOT)) {
            case "help":
                return cmdHelp(s);
            case "reload":
                return cmdReload(s);
            case "delete":
                return cmdDelete(s, a);
            case "allow":
                return cmdStatus(s, a, "FAIR", "allow");
            case "deny":
                return cmdStatus(s, a, "UNFAIR", "deny");
            case "replay":
                return cmdReplay(s, a);
            default:
                return cmdReport(s, a);
        }
    }

    private boolean cmdHelp(CommandSender s) {
        if (!access.can(s, "help")) {
            send(s, "messages.no-permission");
            return true;
        }
        for (String line : getConfig().getStringList("messages.help")) {
            s.sendMessage(comp(line.replace("%prefix%", getConfig().getString("messages.prefix", ""))));
        }
        return true;
    }

    private boolean cmdReload(CommandSender s) {
        if (!access.can(s, "reload")) {
            send(s, "messages.no-permission");
            return true;
        }
        access.load();
        store.load();
        applyConfig();
        send(s, "messages.reloaded");
        return true;
    }

    private boolean cmdDelete(CommandSender s, String[] a) {
        if (!access.can(s, "delete")) {
            send(s, "messages.no-permission");
            return true;
        }
        if (a.length < 2) {
            send(s, "messages.usage-delete");
            return true;
        }
        PlayerEntry pe = store.findByName(a[1]);
        if (pe == null) {
            send(s, "messages.unknown-player", "%player%", esc(a[1]));
            return true;
        }
        Integer only = null;
        if (a.length > 2) {
            try {
                only = Integer.parseInt(a[2].replace("#", ""));
            } catch (NumberFormatException e) {
                send(s, "messages.usage-delete");
                return true;
            }
        }
        int n = store.delete(pe.uuid, only);
        send(s, n > 0 ? "messages.deleted" : "messages.delete-none", "%player%", esc(pe.name), "%count%", String.valueOf(n));
        return true;
    }

    private boolean cmdStatus(CommandSender s, String[] a, String status, String key) {
        if (!access.can(s, key)) {
            send(s, "messages.no-permission");
            return true;
        }
        if (a.length < 2) {
            send(s, "messages.usage-" + key);
            return true;
        }
        PlayerEntry pe = store.findByName(a[1]);
        if (pe == null) {
            send(s, "messages.unknown-player", "%player%", esc(a[1]));
            return true;
        }
        store.setStatus(pe.uuid, status);
        send(s, "messages.status-set", "%player%", esc(pe.name), "%status%", statusText(status));
        return true;
    }

    private boolean cmdReplay(CommandSender s, String[] a) {
        if (!(s instanceof Player)) {
            s.sendMessage("Only players can use this.");
            return true;
        }
        Player p = (Player) s;
        if (!access.can(s, "replay")) {
            send(s, "messages.no-permission");
            return true;
        }
        ReplaySession ss = session(p);
        if (ss == null) {
            send(s, "messages.no-replay");
            return true;
        }
        ss.control(a);
        return true;
    }

    private boolean cmdReport(CommandSender s, String[] a) {
        if (!(s instanceof Player)) {
            s.sendMessage("Only players can report.");
            return true;
        }
        Player r = (Player) s;
        if (!r.hasPermission("report.use")) {
            send(s, "messages.no-permission");
            return true;
        }
        Player t = Bukkit.getPlayerExact(a[0]);
        if (t == null) {
            send(s, "messages.player-offline", "%player%", esc(a[0]));
            return true;
        }
        if (t.getUniqueId().equals(r.getUniqueId())) {
            send(s, "messages.self-report");
            return true;
        }
        long now = System.currentTimeMillis();
        Long last = cooldowns.get(r.getUniqueId().toString());
        long cd = getConfig().getLong("report.cooldown-seconds", 30) * 1000L;
        if (last != null && now - last < cd) {
            send(s, "messages.cooldown", "%seconds%", String.valueOf((cd - (now - last)) / 1000 + 1));
            return true;
        }
        String pair = r.getUniqueId() + ">" + t.getUniqueId();
        Long lastPair = cooldowns.get(pair);
        long pcd = getConfig().getLong("report.pair-cooldown-seconds", 300) * 1000L;
        if (lastPair != null && now - lastPair < pcd) {
            send(s, "messages.pair-cooldown", "%player%", esc(t.getName()));
            return true;
        }

        String reason = a.length > 1 ? String.join(" ", Arrays.copyOfRange(a, 1, a.length)) : "";
        int max = getConfig().getInt("report.max-reason-length", 100);
        if (reason.length() > max) {
            reason = reason.substring(0, max);
        }
        if (reason.isBlank()) {
            reason = getConfig().getString("messages.no-reason", "No reason given");
        }

        ReplayData rd = recorder.snapshot(t, r);
        if (rd == null) {
            send(s, "messages.no-data", "%player%", esc(t.getName()));
            return true;
        }
        int id = store.newId();
        ReportEntry re = new ReportEntry(id, t.getUniqueId(), r.getUniqueId(), r.getName(), now, reason);
        String[] rsk = textures(r);
        if (rsk != null) {
            re.rSkin = rsk[0];
            re.rSig = rsk[1];
        }
        store.addReport(re, t.getName(), textures(t), getConfig().getBoolean("report.reset-status-on-new-report", true));

        final File file = store.replayFile(id);
        final ReplayData data = rd;
        getServer().getScheduler().runTaskAsynchronously(this, () -> {
            try {
                Codec.write(data, file);
            } catch (IOException e) {
                getLogger().warning("Could not save replay " + id + ": " + e.getMessage());
            }
        });

        cooldowns.put(r.getUniqueId().toString(), now);
        cooldowns.put(pair, now);
        send(r, "messages.reported", "%player%", esc(t.getName()));

        if (getConfig().getBoolean("report.notify-staff", true)) {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (!p.getUniqueId().equals(r.getUniqueId()) && access.can(p, "notify")) {
                    send(p, "messages.notify", "%reporter%", esc(r.getName()), "%player%", esc(t.getName()),
                            "%reason%", esc(re.reason));
                }
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ tab complete

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String label, String[] a) {
        List<String> out = new ArrayList<>();
        if (!cmd.getName().equalsIgnoreCase("report")) {
            return out;
        }
        if (a.length == 1) {
            String start = a[0].toLowerCase(Locale.ROOT);
            for (String k : new String[]{"help", "reload", "delete", "allow", "deny", "replay"}) {
                if (k.startsWith(start) && access.can(s, k.equals("replay") ? "replay" : k)) {
                    out.add(k);
                }
            }
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.getName().toLowerCase(Locale.ROOT).startsWith(start)) {
                    out.add(p.getName());
                }
            }
        } else if (a.length == 2) {
            String sub = a[0].toLowerCase(Locale.ROOT);
            String start = a[1].toLowerCase(Locale.ROOT);
            if (sub.equals("delete") || sub.equals("allow") || sub.equals("deny")) {
                for (PlayerEntry pe : store.players.values()) {
                    if (pe.name.toLowerCase(Locale.ROOT).startsWith(start)) {
                        out.add(pe.name);
                    }
                }
            } else if (sub.equals("replay")) {
                for (String k : new String[]{"pause", "resume", "speed", "skip", "restart", "pov", "free", "focus", "exit"}) {
                    if (k.startsWith(start)) {
                        out.add(k);
                    }
                }
            }
        }
        return out;
    }
}
