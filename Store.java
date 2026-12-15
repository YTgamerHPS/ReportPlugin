package dev.ytgamerhps.report;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** reports.yml + replays/<id>.rep */
final class Store {
    private final ReportPlugin plugin;
    private final File file;
    final Map<UUID, PlayerEntry> players = new LinkedHashMap<>();
    final Map<Integer, ReportEntry> reports = new LinkedHashMap<>();
    private int nextId = 1;

    Store(ReportPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "reports.yml");
    }

    File replayFile(int id) {
        return new File(plugin.getDataFolder(), "replays/" + id + ".rep");
    }

    int newId() {
        return nextId++;
    }

    void load() {
        players.clear();
        reports.clear();
        if (!file.exists()) {
            return;
        }
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        nextId = Math.max(1, y.getInt("next-id", 1));
        ConfigurationSection ps = y.getConfigurationSection("players");
        if (ps != null) {
            for (String k : ps.getKeys(false)) {
                try {
                    UUID id = UUID.fromString(k);
                    PlayerEntry pe = new PlayerEntry(id, ps.getString(k + ".name", "?"));
                    pe.status = ps.getString(k + ".status", "REVIEW");
                    pe.skinValue = ps.getString(k + ".skin", "");
                    pe.skinSig = ps.getString(k + ".sig", "");
                    players.put(id, pe);
                } catch (IllegalArgumentException ignored) {
                    // bad uuid
                }
            }
        }
        ConfigurationSection rs = y.getConfigurationSection("reports");
        if (rs != null) {
            for (String k : rs.getKeys(false)) {
                try {
                    int id = Integer.parseInt(k);
                    ReportEntry r = new ReportEntry(id, UUID.fromString(rs.getString(k + ".target", "")),
                            UUID.fromString(rs.getString(k + ".reporter", "")), rs.getString(k + ".reporter-name", "?"),
                            rs.getLong(k + ".time", 0L), rs.getString(k + ".reason", ""));
                    r.rSkin = rs.getString(k + ".r-skin", "");
                    r.rSig = rs.getString(k + ".r-sig", "");
                    reports.put(id, r);
                    nextId = Math.max(nextId, id + 1);
                } catch (IllegalArgumentException ignored) {
                    // bad entry
                }
            }
        }
    }

    void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("next-id", nextId);
        for (PlayerEntry p : players.values()) {
            String b = "players." + p.uuid + ".";
            y.set(b + "name", p.name);
            y.set(b + "status", p.status);
            y.set(b + "skin", p.skinValue);
            y.set(b + "sig", p.skinSig);
        }
        for (ReportEntry r : reports.values()) {
            String b = "reports." + r.id + ".";
            y.set(b + "target", r.target.toString());
            y.set(b + "reporter", r.reporter.toString());
            y.set(b + "reporter-name", r.reporterName);
            y.set(b + "time", r.time);
            y.set(b + "reason", r.reason);
            y.set(b + "r-skin", r.rSkin);
            y.set(b + "r-sig", r.rSig);
        }
        try {
            plugin.getDataFolder().mkdirs();
            y.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not save reports.yml: " + e.getMessage());
        }
    }

    PlayerEntry findByName(String name) {
        for (PlayerEntry p : players.values()) {
            if (p.name.equalsIgnoreCase(name)) {
                return p;
            }
        }
        return null;
    }

    /** Newest first. */
    List<ReportEntry> reportsOf(UUID target) {
        List<ReportEntry> list = new ArrayList<>();
        for (ReportEntry r : reports.values()) {
            if (r.target.equals(target)) {
                list.add(r);
            }
        }
        list.sort((a, b) -> Long.compare(b.time, a.time));
        return list;
    }

    PlayerEntry addReport(ReportEntry r, String targetName, String[] skin, boolean resetStatus) {
        PlayerEntry pe = players.computeIfAbsent(r.target, k -> new PlayerEntry(k, targetName));
        pe.name = targetName;
        if (skin != null) {
            pe.skinValue = skin[0] == null ? "" : skin[0];
            pe.skinSig = skin[1] == null ? "" : skin[1];
        }
        if (resetStatus) {
            pe.status = "REVIEW";
        }
        reports.put(r.id, r);
        save();
        return pe;
    }

    void setStatus(UUID id, String status) {
        PlayerEntry pe = players.get(id);
        if (pe != null) {
            pe.status = status;
            save();
        }
    }

    /** Deletes all reports of a player (or only one id). Returns how many were removed. */
    int delete(UUID target, Integer onlyId) {
        int count = 0;
        Iterator<ReportEntry> it = reports.values().iterator();
        while (it.hasNext()) {
            ReportEntry r = it.next();
            if (r.target.equals(target) && (onlyId == null || r.id == onlyId)) {
                it.remove();
                replayFile(r.id).delete();
                count++;
            }
        }
        if (reportsOf(target).isEmpty()) {
            players.remove(target);
        }
        save();
        return count;
    }

    void purgeOld(int days) {
        if (days <= 0) {
            return;
        }
        long limit = System.currentTimeMillis() - days * 86400000L;
        List<ReportEntry> old = new ArrayList<>();
        for (ReportEntry r : reports.values()) {
            if (r.time < limit) {
                old.add(r);
            }
        }
        for (ReportEntry r : old) {
            delete(r.target, r.id);
        }
    }

    List<ReportEntry> all() {
        return Collections.unmodifiableList(new ArrayList<>(reports.values()));
    }
}
