package dev.ytgamerhps.report;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerAnimationType;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

/** Keeps the last N seconds of every player in memory (ring buffer). */
final class Recorder implements Listener {

    /** Ring buffer of frames of one player. */
    static final class Buffer {
        final int cap;
        int size = 0;
        int head = 0;
        final int[] tick;
        final short[] world;
        final double[] x, y, z;
        final float[] yaw, pitch;
        final byte[] flags;
        final ArrayDeque<Ev> events = new ArrayDeque<>();

        Buffer(int cap) {
            this.cap = cap;
            tick = new int[cap];
            world = new short[cap];
            x = new double[cap];
            y = new double[cap];
            z = new double[cap];
            yaw = new float[cap];
            pitch = new float[cap];
            flags = new byte[cap];
        }

        void add(int t, short w, double px, double py, double pz, float yw, float pt, byte fl) {
            int i = head;
            tick[i] = t;
            world[i] = w;
            x[i] = px;
            y[i] = py;
            z[i] = pz;
            yaw[i] = yw;
            pitch[i] = pt;
            flags[i] = fl;
            head = (head + 1) % cap;
            if (size < cap) {
                size++;
            }
        }

        ActorData freeze(UUID id, String name, byte role) {
            ActorData a = new ActorData();
            a.uuid = id;
            a.name = name;
            a.role = role;
            a.n = size;
            a.tick = new int[size];
            a.world = new short[size];
            a.x = new double[size];
            a.y = new double[size];
            a.z = new double[size];
            a.yaw = new float[size];
            a.pitch = new float[size];
            a.flags = new byte[size];
            int start = (head - size + cap) % cap;
            for (int k = 0; k < size; k++) {
                int i = (start + k) % cap;
                a.tick[k] = tick[i];
                a.world[k] = world[i];
                a.x[k] = x[i];
                a.y[k] = y[i];
                a.z[k] = z[i];
                a.yaw[k] = yaw[i];
                a.pitch[k] = pitch[i];
                a.flags[k] = flags[i];
            }
            int first = size > 0 ? a.tick[0] : 0;
            for (Ev e : events) {
                if (e.tick >= first) {
                    a.events.add(e);
                }
            }
            return a;
        }
    }

    private final ReportPlugin plugin;
    private final Map<UUID, Buffer> buffers = new HashMap<>();
    private final List<UUID> worlds = new ArrayList<>();
    private BukkitTask task;
    private int tickNow = 0;
    private int interval = 1;
    private int seconds = 120;
    private int cap = 2400;
    private boolean recordEvents = true;

    Recorder(ReportPlugin plugin) {
        this.plugin = plugin;
    }

    void reconfigure() {
        interval = Math.max(1, plugin.getConfig().getInt("recording.interval-ticks", 1));
        seconds = Math.max(10, plugin.getConfig().getInt("recording.seconds", 120));
        recordEvents = plugin.getConfig().getBoolean("recording.record-events", true);
        cap = Math.max(10, seconds * 20 / interval + 5);
        buffers.clear();
    }

    void start() {
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
    }

    void stop() {
        if (task != null) {
            task.cancel();
        }
    }

    int interval() {
        return interval;
    }

    private short worldIdx(World w) {
        int i = worlds.indexOf(w.getUID());
        if (i < 0) {
            worlds.add(w.getUID());
            i = worlds.size() - 1;
        }
        return (short) i;
    }

    private Buffer buf(Player p) {
        return buffers.computeIfAbsent(p.getUniqueId(), k -> new Buffer(cap));
    }

    private void tick() {
        tickNow++;
        if (tickNow % interval != 0) {
            return;
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.isDead() || plugin.inReplay(p)) {
                continue;
            }
            Location l = p.getLocation();
            byte f = 0;
            if (p.isSneaking()) {
                f |= 1;
            }
            if (p.isSprinting()) {
                f |= 2;
            }
            if (p.isSwimming()) {
                f |= 4;
            }
            if (p.isGliding()) {
                f |= 8;
            }
            buf(p).add(tickNow, worldIdx(l.getWorld()), l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch(), f);
        }
    }

    private void ev(Player p, byte type, String text) {
        if (!recordEvents) {
            return;
        }
        Buffer b = buf(p);
        b.events.addLast(new Ev(tickNow, type, text));
        int maxAge = seconds * 20 + interval * 2;
        while (!b.events.isEmpty() && b.events.peekFirst().tick < tickNow - maxAge) {
            b.events.pollFirst();
        }
    }

    // ------------------------------------------------------------------ snapshot at report time

    /** Copies the last seconds of the suspect, the reporter and nearby players. Returns null if there is no data. */
    ReplayData snapshot(Player suspect, Player reporter) {
        Buffer sb = buffers.get(suspect.getUniqueId());
        if (sb == null || sb.size < 2) {
            return null;
        }
        ReplayData d = new ReplayData();
        d.interval = interval;
        d.worlds.addAll(worlds);
        d.actors.add(actor(suspect, (byte) 0));

        if (!reporter.getUniqueId().equals(suspect.getUniqueId())) {
            ActorData r = actor(reporter, (byte) 1);
            if (r != null) {
                d.actors.add(r);
            }
        }
        double radius = plugin.getConfig().getDouble("report.nearby-radius", 48);
        int max = plugin.getConfig().getInt("report.nearby-max-players", 8);
        int count = 0;
        for (Player p : suspect.getWorld().getPlayers()) {
            if (count >= max) {
                break;
            }
            if (p.getUniqueId().equals(suspect.getUniqueId()) || p.getUniqueId().equals(reporter.getUniqueId())) {
                continue;
            }
            if (p.getGameMode() == GameMode.SPECTATOR || plugin.inReplay(p)) {
                continue;
            }
            if (p.getLocation().distance(suspect.getLocation()) > radius) {
                continue;
            }
            ActorData a = actor(p, (byte) 2);
            if (a != null) {
                d.actors.add(a);
                count++;
            }
        }
        return d;
    }

    private ActorData actor(Player p, byte role) {
        Buffer b = buffers.get(p.getUniqueId());
        if (b == null || b.size == 0) {
            return null;
        }
        ActorData a = b.freeze(p.getUniqueId(), p.getName(), role);
        String[] sk = ReportPlugin.textures(p);
        if (sk != null) {
            a.skinValue = sk[0] == null ? "" : sk[0];
            a.skinSig = sk[1] == null ? "" : sk[1];
        }
        EntityEquipment eq = p.getEquipment();
        put(a, (byte) 0, eq.getHelmet());
        put(a, (byte) 1, eq.getChestplate());
        put(a, (byte) 2, eq.getLeggings());
        put(a, (byte) 3, eq.getBoots());
        put(a, (byte) 4, eq.getItemInMainHand());
        put(a, (byte) 5, eq.getItemInOffHand());
        return a;
    }

    private static void put(ActorData a, byte slot, ItemStack it) {
        if (it != null && !it.getType().isAir()) {
            a.equip.put(slot, it.serializeAsBytes());
        }
    }

    // ------------------------------------------------------------------ events

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwing(PlayerAnimationEvent e) {
        if (e.getAnimationType() == PlayerAnimationType.ARM_SWING) {
            ev(e.getPlayer(), Ev.SWING, "");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        String dmg = String.format("%.1f", e.getFinalDamage());
        Entity damager = e.getDamager();
        Player attacker = null;
        if (damager instanceof Player) {
            attacker = (Player) damager;
        } else if (damager instanceof Projectile && ((Projectile) damager).getShooter() instanceof Player) {
            attacker = (Player) ((Projectile) damager).getShooter();
        }
        if (attacker != null) {
            String dist = String.format("%.1f", attacker.getLocation().distance(e.getEntity().getLocation()));
            ev(attacker, Ev.ATTACK, e.getEntity().getName() + " (" + dmg + " dmg, " + dist + " blocks)");
        }
        if (e.getEntity() instanceof Player) {
            ev((Player) e.getEntity(), Ev.HURT, damager.getName() + " (" + dmg + " dmg)");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent e) {
        ev(e.getEntity(), Ev.DEATH, "");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        ev(e.getPlayer(), Ev.BREAK, e.getBlock().getType().name());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        ev(e.getPlayer(), Ev.PLACE, e.getBlockPlaced().getType().name());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        ev(e.getPlayer(), Ev.TELEPORT, "");
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        buffers.remove(e.getPlayer().getUniqueId());
    }
}
