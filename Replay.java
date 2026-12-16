package dev.ytgamerhps.report;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

/**
 * Plays a saved report for one staff member.
 * Every recorded player becomes a visible-only-to-staff Mannequin that walks the recorded path.
 * The staff member is in spectator mode and spectates the suspect (press F5 yourself for 3rd person).
 */
final class ReplaySession {

    private final ReportPlugin plugin;
    private final Player staff;
    private final ReplayData data;
    private final ReportEntry report;
    private final List<ActorData> actors = new ArrayList<>();
    private final Map<ActorData, Mannequin> ghosts = new LinkedHashMap<>();
    private final Map<ActorData, Pose> poses = new HashMap<>();

    private ActorData focus;
    private double t = 0;
    private double lastT = 0;
    private double speed = 1.0;
    private boolean paused = false;
    private boolean pov = true;
    private boolean stopped = false;
    private int t0 = 0;
    private int length = 0;
    private int sessionTick = 0;
    private int lastEventTick = -1000;
    private String lastEvent = "";
    private Location backLoc;
    private GameMode backMode;
    private BukkitTask task;

    ReplaySession(ReportPlugin plugin, Player staff, ReplayData data, ReportEntry report) {
        this.plugin = plugin;
        this.staff = staff;
        this.data = data;
        this.report = report;
    }

    // ------------------------------------------------------------------ start / stop

    boolean start() {
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (ActorData a : data.actors) {
            if (a.n > 0) {
                actors.add(a);
                min = Math.min(min, a.tick[0]);
                max = Math.max(max, a.tick[a.n - 1]);
            }
        }
        if (actors.isEmpty()) {
            return false;
        }
        t0 = min;
        length = Math.max(0, max - min);
        focus = actors.get(0);
        speed = plugin.getConfig().getDouble("replay.default-speed", 1.0);
        lastT = t0;

        Location first = at(focus, t0);
        if (first == null) {
            return false;
        }
        backLoc = staff.getLocation();
        backMode = staff.getGameMode();
        staff.setGameMode(GameMode.SPECTATOR);
        staff.teleport(first);

        for (ActorData a : actors) {
            Location l = at(a, t0);
            if (l == null) {
                continue;
            }
            Mannequin m = spawn(a, l);
            if (m != null) {
                ghosts.put(a, m);
                staff.showEntity(plugin, m);
            }
        }
        if (ghosts.isEmpty()) {
            staff.setGameMode(backMode);
            staff.teleport(backLoc);
            return false;
        }

        plugin.send(staff, "messages.replay-started", "%id%", String.valueOf(report.id),
                "%player%", plugin.esc(focus.name), "%date%", plugin.date(report.time), "%time%", plugin.time(report.time));
        sendPanel();
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 2L, 1L);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!stopped && pov) {
                lock(focus);
            }
        }, 5L);
        return true;
    }

    void stop(boolean restore) {
        if (stopped) {
            return;
        }
        stopped = true;
        if (task != null) {
            task.cancel();
        }
        for (Mannequin m : ghosts.values()) {
            if (m != null) {
                m.remove();
            }
        }
        ghosts.clear();
        plugin.sessionEnded(staff);
        if (staff.isOnline()) {
            staff.setSpectatorTarget(null);
            if (restore) {
                staff.setGameMode(backMode == null ? GameMode.SURVIVAL : backMode);
                if (backLoc != null) {
                    staff.teleport(backLoc);
                }
            }
            plugin.send(staff, "messages.replay-ended");
        }
    }

    // ------------------------------------------------------------------ ghosts

    private Mannequin spawn(ActorData a, Location l) {
        try {
            return l.getWorld().spawn(l, Mannequin.class, m -> {
                m.setVisibleByDefault(false);
                m.setPersistent(false);
                m.setInvulnerable(true);
                m.setGravity(false);
                m.setSilent(true);
                m.setImmovable(true);
                m.setCollidable(false);
                m.setDescription(null);
                if (plugin.getConfig().getBoolean("replay.show-names", true)) {
                    String key = a.role == 0 ? "replay.names.suspect" : a.role == 1 ? "replay.names.reporter" : "replay.names.nearby";
                    m.customName(plugin.comp(plugin.fmt(plugin.msg(key), "%player%", plugin.esc(a.name))));
                    m.setCustomNameVisible(true);
                }
                if (a.role == 0 && plugin.getConfig().getBoolean("replay.glow-suspect", true)) {
                    m.setGlowing(true);
                }
                if (!a.skinValue.isEmpty()) {
                    PlayerProfile pr = Bukkit.createProfile(a.uuid, a.name);
                    pr.setProperty(new ProfileProperty("textures", a.skinValue, a.skinSig.isEmpty() ? null : a.skinSig));
                    m.setProfile(ResolvableProfile.resolvableProfile(pr));
                }
                EntityEquipment eq = m.getEquipment();
                eq.setHelmet(item(a, 0));
                eq.setChestplate(item(a, 1));
                eq.setLeggings(item(a, 2));
                eq.setBoots(item(a, 3));
                eq.setItemInMainHand(item(a, 4));
                eq.setItemInOffHand(item(a, 5));
            });
        } catch (Throwable ex) {
            plugin.getLogger().warning("Could not spawn replay entity: " + ex.getMessage());
            return null;
        }
    }

    private static ItemStack item(ActorData a, int slot) {
        byte[] b = a.equip.get((byte) slot);
        if (b == null) {
            return null;
        }
        try {
            return ItemStack.deserializeBytes(b);
        } catch (Exception e) {
            return null;
        }
    }

    private void lock(ActorData a) {
        Mannequin m = ghosts.get(a);
        if (m != null && m.isValid()) {
            if (staff.getGameMode() != GameMode.SPECTATOR) {
                staff.setGameMode(GameMode.SPECTATOR);
            }
            staff.setSpectatorTarget(m);
        }
    }

    // ------------------------------------------------------------------ timeline

    private int floor(ActorData a, double time) {
        int hi = a.n - 1;
        if (time <= a.tick[0]) {
            return 0;
        }
        if (time >= a.tick[hi]) {
            return hi;
        }
        int lo = 0;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (a.tick[mid] <= time) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }

    private static float wrap(float d) {
        while (d > 180) {
            d -= 360;
        }
        while (d < -180) {
            d += 360;
        }
        return d;
    }

    private Location at(ActorData a, double time) {
        int i = floor(a, time);
        int j = Math.min(i + 1, a.n - 1);
        if (a.world[i] < 0 || a.world[i] >= data.worlds.size()) {
            return null;
        }
        World w = Bukkit.getWorld(data.worlds.get(a.world[i]));
        if (w == null) {
            return null;
        }
        double x = a.x[i];
        double y = a.y[i];
        double z = a.z[i];
        float yaw = a.yaw[i];
        float pitch = a.pitch[i];
        if (j != i && a.tick[j] > a.tick[i] && a.world[i] == a.world[j]) {
            double f = Math.max(0, Math.min(1, (time - a.tick[i]) / (a.tick[j] - a.tick[i])));
            double dx = a.x[j] - x;
            double dy = a.y[j] - y;
            double dz = a.z[j] - z;
            if (dx * dx + dy * dy + dz * dz < 256) {
                x += dx * f;
                y += dy * f;
                z += dz * f;
                yaw += wrap(a.yaw[j] - yaw) * (float) f;
                pitch += (a.pitch[j] - pitch) * (float) f;
            }
        }
        return new Location(w, x, y, z, yaw, pitch);
    }

    private void place(ActorData a, Mannequin m, double time) {
        Location l = at(a, time);
        if (l == null) {
            return;
        }
        m.teleport(l);
        m.setRotation(l.getYaw(), l.getPitch());
        byte fl = a.flags[floor(a, time)];
        Pose p = (fl & 4) != 0 ? Pose.SWIMMING : (fl & 8) != 0 ? Pose.FALL_FLYING : (fl & 1) != 0 ? Pose.SNEAKING : Pose.STANDING;
        if (poses.get(a) != p) {
            try {
                m.setPose(p, true);
            } catch (Throwable ignored) {
                // pose not allowed for mannequins
            }
            poses.put(a, p);
        }
    }

    private void tick() {
        if (stopped) {
            return;
        }
        if (!staff.isOnline()) {
            stop(false);
            return;
        }
        sessionTick++;
        if (!paused) {
            t += speed;
            if (t >= length) {
                String end = plugin.getConfig().getString("replay.on-end", "PAUSE").toUpperCase(Locale.ROOT);
                if (end.equals("LOOP")) {
                    t = 0;
                    lastT = t0;
                } else if (end.equals("EXIT")) {
                    stop(true);
                    return;
                } else {
                    t = length;
                    paused = true;
                }
            }
        }
        double now = t0 + t;
        for (Map.Entry<ActorData, Mannequin> en : ghosts.entrySet()) {
            Mannequin m = en.getValue();
            if (m != null && m.isValid()) {
                place(en.getKey(), m, now);
            }
        }
        fire(lastT, now);
        lastT = now;
        if (sessionTick % 2 == 0) {
            hud();
        }
    }

    private void fire(double from, double to) {
        if (to <= from) {
            return;
        }
        for (Map.Entry<ActorData, Mannequin> en : ghosts.entrySet()) {
            ActorData a = en.getKey();
            Mannequin m = en.getValue();
            if (m == null || !m.isValid()) {
                continue;
            }
            for (Ev e : a.events) {
                if (e.tick > from && e.tick <= to) {
                    try {
                        if (e.type == Ev.SWING || e.type == Ev.ATTACK) {
                            m.swingMainHand();
                        } else if (e.type == Ev.HURT) {
                            m.playHurtAnimation(0f);
                        }
                    } catch (Throwable ignored) {
                        // animation not supported
                    }
                    if (a == focus && e.type != Ev.SWING) {
                        lastEvent = label(e);
                        lastEventTick = sessionTick;
                    }
                }
            }
        }
    }

    private String label(Ev e) {
        switch (e.type) {
            case Ev.ATTACK:
                return "Hit " + plugin.esc(e.text);
            case Ev.HURT:
                return "Hurt by " + plugin.esc(e.text);
            case Ev.DEATH:
                return "Died";
            case Ev.BREAK:
                return "Broke " + plugin.esc(e.text);
            case Ev.PLACE:
                return "Placed " + plugin.esc(e.text);
            case Ev.TELEPORT:
                return "Teleported";
            default:
                return "";
        }
    }

    private static String clock(int seconds) {
        return String.format("%02d:%02d", seconds / 60, seconds % 60);
    }

    private void hud() {
        String ev = sessionTick - lastEventTick < 50 ? lastEvent : "";
        String line = plugin.fmt(plugin.msg("replay.actionbar"),
                "%id%", String.valueOf(report.id),
                "%time%", clock((int) (t / 20)) + "/" + clock(length / 20),
                "%state%", paused ? "PAUSED" : "PLAYING",
                "%speed%", String.valueOf(speed),
                "%focus%", plugin.esc(focus.name),
                "%event%", ev);
        staff.sendActionBar(plugin.comp(line));
    }

    private void sendPanel() {
        Component c = plugin.comp(plugin.msg("replay.panel"));
        staff.sendMessage(c);
    }

    // ------------------------------------------------------------------ controls (/report replay ...)

    void control(String[] a) {
        if (a.length < 2) {
            sendPanel();
            return;
        }
        switch (a[1].toLowerCase(Locale.ROOT)) {
            case "pause":
                paused = true;
                break;
            case "resume":
            case "play":
                paused = false;
                if (t >= length) {
                    t = 0;
                    lastT = t0;
                }
                break;
            case "toggle":
                paused = !paused;
                break;
            case "speed":
                if (a.length > 2) {
                    try {
                        speed = Math.max(0.1, Math.min(8.0, Double.parseDouble(a[2])));
                    } catch (NumberFormatException ignored) {
                        // keep old speed
                    }
                }
                break;
            case "skip":
                double sec = plugin.getConfig().getDouble("replay.skip-seconds", 5);
                if (a.length > 2) {
                    try {
                        sec = Double.parseDouble(a[2]);
                    } catch (NumberFormatException ignored) {
                        // use default
                    }
                }
                t = Math.max(0, Math.min(length, t + sec * 20));
                lastT = t0 + t;
                break;
            case "restart":
                t = 0;
                lastT = t0;
                paused = false;
                break;
            case "pov":
                pov = true;
                lock(focus);
                break;
            case "free":
                pov = false;
                staff.setSpectatorTarget(null);
                break;
            case "focus":
                if (a.length > 2) {
                    for (ActorData x : actors) {
                        if (x.name.equalsIgnoreCase(a[2]) && ghosts.containsKey(x)) {
                            focus = x;
                            if (pov) {
                                lock(focus);
                            }
                        }
                    }
                }
                break;
            case "exit":
            case "stop":
                stop(true);
                return;
            default:
                sendPanel();
                return;
        }
        hud();
    }
}
