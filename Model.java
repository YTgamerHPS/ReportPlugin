package dev.ytgamerhps.report;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** One event inside a replay (hit, swing, damage ...). */
final class Ev {
    static final byte SWING = 0, ATTACK = 1, HURT = 2, DEATH = 3, BREAK = 4, PLACE = 5, TELEPORT = 6;
    final int tick;
    final byte type;
    final String text;

    Ev(int tick, byte type, String text) {
        this.tick = tick;
        this.type = type;
        this.text = text;
    }
}

/** Recorded frames of one player. */
final class ActorData {
    UUID uuid;
    String name;
    byte role;   // 0 suspect, 1 reporter, 2 nearby
    String skinValue = "";
    String skinSig = "";
    final Map<Byte, byte[]> equip = new LinkedHashMap<>();   // 0 head 1 chest 2 legs 3 feet 4 main 5 off
    int n;
    int[] tick;
    short[] world;
    double[] x, y, z;
    float[] yaw, pitch;
    byte[] flags;     // 1 sneak, 2 sprint, 4 swim, 8 glide
    final List<Ev> events = new ArrayList<>();
}

final class ReplayData {
    int interval = 1;
    final List<UUID> worlds = new ArrayList<>();
    final List<ActorData> actors = new ArrayList<>();
}

final class ReportEntry {
    final int id;
    final UUID target;
    final UUID reporter;
    final String reporterName;
    final long time;
    final String reason;
    String rSkin = "";
    String rSig = "";

    ReportEntry(int id, UUID target, UUID reporter, String reporterName, long time, String reason) {
        this.id = id;
        this.target = target;
        this.reporter = reporter;
        this.reporterName = reporterName;
        this.time = time;
        this.reason = reason;
    }
}

final class PlayerEntry {
    final UUID uuid;
    String name;
    String status = "REVIEW";   // REVIEW, FAIR, UNFAIR
    String skinValue = "";
    String skinSig = "";

    PlayerEntry(UUID uuid, String name) {
        this.uuid = uuid;
        this.name = name;
    }
}

/** Reads and writes replay files (gzip). */
final class Codec {
    private Codec() {}

    static void write(ReplayData d, File f) throws IOException {
        f.getParentFile().mkdirs();
        try (DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(new GZIPOutputStream(new FileOutputStream(f))))) {
            out.writeInt(1);
            out.writeInt(d.interval);
            out.writeInt(d.worlds.size());
            for (UUID u : d.worlds) {
                out.writeLong(u.getMostSignificantBits());
                out.writeLong(u.getLeastSignificantBits());
            }
            out.writeInt(d.actors.size());
            for (ActorData a : d.actors) {
                out.writeLong(a.uuid.getMostSignificantBits());
                out.writeLong(a.uuid.getLeastSignificantBits());
                out.writeUTF(a.name);
                out.writeByte(a.role);
                out.writeUTF(a.skinValue);
                out.writeUTF(a.skinSig);
                out.writeInt(a.equip.size());
                for (Map.Entry<Byte, byte[]> e : a.equip.entrySet()) {
                    out.writeByte(e.getKey());
                    out.writeInt(e.getValue().length);
                    out.write(e.getValue());
                }
                out.writeInt(a.n);
                for (int i = 0; i < a.n; i++) {
                    out.writeInt(a.tick[i]);
                    out.writeShort(a.world[i]);
                    out.writeDouble(a.x[i]);
                    out.writeDouble(a.y[i]);
                    out.writeDouble(a.z[i]);
                    out.writeFloat(a.yaw[i]);
                    out.writeFloat(a.pitch[i]);
                    out.writeByte(a.flags[i]);
                }
                out.writeInt(a.events.size());
                for (Ev e : a.events) {
                    out.writeInt(e.tick);
                    out.writeByte(e.type);
                    String t = e.text == null ? "" : e.text;
                    out.writeUTF(t.length() > 200 ? t.substring(0, 200) : t);
                }
            }
        }
    }

    static ReplayData read(File f) throws IOException {
        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(new GZIPInputStream(new FileInputStream(f))))) {
            in.readInt();   // version
            ReplayData d = new ReplayData();
            d.interval = in.readInt();
            int wc = in.readInt();
            for (int i = 0; i < wc; i++) {
                d.worlds.add(new UUID(in.readLong(), in.readLong()));
            }
            int ac = in.readInt();
            for (int k = 0; k < ac; k++) {
                ActorData a = new ActorData();
                a.uuid = new UUID(in.readLong(), in.readLong());
                a.name = in.readUTF();
                a.role = in.readByte();
                a.skinValue = in.readUTF();
                a.skinSig = in.readUTF();
                int ec = in.readInt();
                for (int i = 0; i < ec; i++) {
                    byte slot = in.readByte();
                    byte[] b = new byte[in.readInt()];
                    in.readFully(b);
                    a.equip.put(slot, b);
                }
                a.n = in.readInt();
                a.tick = new int[a.n];
                a.world = new short[a.n];
                a.x = new double[a.n];
                a.y = new double[a.n];
                a.z = new double[a.n];
                a.yaw = new float[a.n];
                a.pitch = new float[a.n];
                a.flags = new byte[a.n];
                for (int i = 0; i < a.n; i++) {
                    a.tick[i] = in.readInt();
                    a.world[i] = in.readShort();
                    a.x[i] = in.readDouble();
                    a.y[i] = in.readDouble();
                    a.z[i] = in.readDouble();
                    a.yaw[i] = in.readFloat();
                    a.pitch[i] = in.readFloat();
                    a.flags[i] = in.readByte();
                }
                int evc = in.readInt();
                for (int i = 0; i < evc; i++) {
                    a.events.add(new Ev(in.readInt(), in.readByte(), in.readUTF()));
                }
                d.actors.add(a);
            }
            return d;
        }
    }
}
