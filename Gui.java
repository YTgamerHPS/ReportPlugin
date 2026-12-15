package dev.ytgamerhps.report;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

/** /reports menu (all reported players) and the per player report list. */
final class Gui implements Listener {

    static final class Holder implements InventoryHolder {
        final boolean detail;
        final int page;
        final UUID target;
        int pages = 1;
        final Map<Integer, UUID> players = new HashMap<>();
        final Map<Integer, ReportEntry> reps = new HashMap<>();
        private Inventory inv;

        Holder(boolean detail, int page, UUID target) {
            this.detail = detail;
            this.page = page;
            this.target = target;
        }

        void set(Inventory inv) {
            this.inv = inv;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private static final int PER_PAGE = 45;
    private final ReportPlugin plugin;

    Gui(ReportPlugin plugin) {
        this.plugin = plugin;
    }

    private FileConfiguration cfg() {
        return plugin.getConfig();
    }

    private Component c(String s) {
        return ReportPlugin.MM.deserialize(s).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    private Material mat(String key, Material def) {
        Material m = Material.matchMaterial(cfg().getString(key, def.name()));
        return m == null ? def : m;
    }

    private ItemStack item(Material m, String name, List<String> lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(c(name));
        if (lore != null) {
            List<Component> l = new ArrayList<>();
            for (String s : lore) {
                l.add(c(s));
            }
            meta.lore(l);
        }
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        it.setItemMeta(meta);
        return it;
    }

    /** Head with the skin that was saved last (so it also works for offline players and skin changes). */
    private ItemStack head(UUID id, String name, String value, String sig, String display, List<String> lore) {
        ItemStack it = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) it.getItemMeta();
        if (value != null && !value.isEmpty()) {
            PlayerProfile pr = Bukkit.createProfile(id, name);
            pr.setProperty(new ProfileProperty("textures", value, sig == null || sig.isEmpty() ? null : sig));
            meta.setPlayerProfile(pr);
        } else {
            meta.setOwningPlayer(Bukkit.getOfflinePlayer(id));
        }
        meta.displayName(c(display));
        List<Component> l = new ArrayList<>();
        for (String s : lore) {
            l.add(c(s));
        }
        meta.lore(l);
        it.setItemMeta(meta);
        return it;
    }

    private List<String> lines(String path, String... kv) {
        List<String> out = new ArrayList<>();
        for (String s : cfg().getStringList(path)) {
            out.add(plugin.fmt(s, kv));
        }
        return out;
    }

    private void bottom(Inventory inv, Holder h, int page, int pages) {
        ItemStack filler = item(mat("gui.filler", Material.BLACK_STAINED_GLASS_PANE), " ", null);
        for (int i = 45; i < 54; i++) {
            inv.setItem(i, filler);
        }
        if (page > 0) {
            inv.setItem(45, item(Material.ARROW, cfg().getString("gui.buttons.prev", "Previous"), null));
        }
        if (page < pages - 1) {
            inv.setItem(53, item(Material.ARROW, cfg().getString("gui.buttons.next", "Next"), null));
        }
    }

    private static int rank(String status) {
        if ("REVIEW".equalsIgnoreCase(status)) {
            return 0;
        }
        return "UNFAIR".equalsIgnoreCase(status) ? 1 : 2;
    }

    // ------------------------------------------------------------------ main menu

    void openMain(Player p, int page) {
        Store st = plugin.store();
        plugin.refreshOnlineSkins();

        final Map<UUID, List<ReportEntry>> rm = new HashMap<>();
        List<PlayerEntry> list = new ArrayList<>();
        for (PlayerEntry pe : st.players.values()) {
            List<ReportEntry> rs = st.reportsOf(pe.uuid);
            if (!rs.isEmpty()) {
                rm.put(pe.uuid, rs);
                list.add(pe);
            }
        }
        final String sort = cfg().getString("gui.sort", "REVIEW_FIRST").toUpperCase(Locale.ROOT);
        list.sort((x, y) -> {
            List<ReportEntry> rx = rm.get(x.uuid);
            List<ReportEntry> ry = rm.get(y.uuid);
            long lx = rx.get(0).time;
            long ly = ry.get(0).time;
            if (sort.equals("RECENT")) {
                return Long.compare(ly, lx);
            }
            if (sort.equals("MOST_REPORTS")) {
                return Integer.compare(ry.size(), rx.size());
            }
            int a = rank(x.status);
            int b = rank(y.status);
            if (a != b) {
                return Integer.compare(a, b);
            }
            if (rx.size() != ry.size()) {
                return Integer.compare(ry.size(), rx.size());
            }
            return Long.compare(ly, lx);
        });

        int pages = Math.max(1, (list.size() + PER_PAGE - 1) / PER_PAGE);
        page = Math.max(0, Math.min(page, pages - 1));
        Holder h = new Holder(false, page, null);
        h.pages = pages;
        Inventory inv = Bukkit.createInventory(h, 54, plugin.comp(plugin.fmt(cfg().getString("gui.main.title", "Reports"),
                "%page%", String.valueOf(page + 1), "%pages%", String.valueOf(pages))));
        h.set(inv);
        bottom(inv, h, page, pages);

        for (int i = 0; i < PER_PAGE; i++) {
            int idx = page * PER_PAGE + i;
            if (idx >= list.size()) {
                break;
            }
            PlayerEntry pe = list.get(idx);
            List<ReportEntry> rs = rm.get(pe.uuid);
            Set<UUID> reporters = new HashSet<>();
            for (ReportEntry r : rs) {
                reporters.add(r.reporter);
            }
            ReportEntry latest = rs.get(0);
            String[] kv = {"%player%", plugin.esc(pe.name), "%status%", plugin.statusText(pe.status),
                    "%count%", String.valueOf(rs.size()), "%reporters%", String.valueOf(reporters.size()),
                    "%last_date%", plugin.date(latest.time), "%last_time%", plugin.time(latest.time)};
            inv.setItem(i, head(pe.uuid, pe.name, pe.skinValue, pe.skinSig,
                    plugin.fmt(cfg().getString("gui.main.name", "%player%"), kv), lines("gui.main.lore", kv)));
            h.players.put(i, pe.uuid);
        }
        p.openInventory(inv);
    }

    // ------------------------------------------------------------------ report list of one player

    void openDetail(Player p, UUID target, int page) {
        Store st = plugin.store();
        PlayerEntry pe = st.players.get(target);
        if (pe == null) {
            openMain(p, 0);
            return;
        }
        List<ReportEntry> rs = st.reportsOf(target);
        int pages = Math.max(1, (rs.size() + PER_PAGE - 1) / PER_PAGE);
        page = Math.max(0, Math.min(page, pages - 1));

        Holder h = new Holder(true, page, target);
        h.pages = pages;
        Inventory inv = Bukkit.createInventory(h, 54, plugin.comp(plugin.fmt(cfg().getString("gui.detail.title", "Reports"),
                "%player%", plugin.esc(pe.name), "%page%", String.valueOf(page + 1), "%pages%", String.valueOf(pages))));
        h.set(inv);
        bottom(inv, h, page, pages);

        for (int i = 0; i < PER_PAGE; i++) {
            int idx = page * PER_PAGE + i;
            if (idx >= rs.size()) {
                break;
            }
            ReportEntry r = rs.get(idx);
            String[] kv = {"%id%", String.valueOf(r.id), "%reporter%", plugin.esc(r.reporterName),
                    "%reason%", plugin.esc(r.reason), "%date%", plugin.date(r.time), "%time%", plugin.time(r.time),
                    "%status%", plugin.statusText(pe.status), "%player%", plugin.esc(pe.name)};
            inv.setItem(i, head(r.reporter, r.reporterName, r.rSkin, r.rSig,
                    plugin.fmt(cfg().getString("gui.detail.name", "#%id%"), kv), lines("gui.detail.lore", kv)));
            h.reps.put(i, r);
        }

        inv.setItem(49, item(Material.BARRIER, cfg().getString("gui.buttons.back", "Back"), null));
        if (cfg().getBoolean("gui.buttons.show-status-buttons", true)) {
            inv.setItem(47, item(mat("gui.buttons.allow-icon", Material.LIME_CONCRETE),
                    cfg().getString("gui.buttons.allow-name", "Fair"), null));
            inv.setItem(51, item(mat("gui.buttons.deny-icon", Material.RED_CONCRETE),
                    cfg().getString("gui.buttons.deny-name", "Unfair"), null));
        }
        p.openInventory(inv);
    }

    // ------------------------------------------------------------------ clicks

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Holder)) {
            return;
        }
        e.setCancelled(true);
        Holder h = (Holder) e.getInventory().getHolder();
        if (!(e.getWhoClicked() instanceof Player)) {
            return;
        }
        Player p = (Player) e.getWhoClicked();
        if (e.getClickedInventory() == null || e.getClickedInventory() != e.getView().getTopInventory()) {
            return;
        }
        int slot = e.getRawSlot();

        if (!h.detail) {
            if (slot == 45 && h.page > 0) {
                openMain(p, h.page - 1);
            } else if (slot == 53 && h.page < h.pages - 1) {
                openMain(p, h.page + 1);
            } else {
                UUID t = h.players.get(slot);
                if (t != null) {
                    openDetail(p, t, 0);
                }
            }
            return;
        }

        if (slot == 45 && h.page > 0) {
            openDetail(p, h.target, h.page - 1);
        } else if (slot == 53 && h.page < h.pages - 1) {
            openDetail(p, h.target, h.page + 1);
        } else if (slot == 49) {
            openMain(p, 0);
        } else if (slot == 47 || slot == 51) {
            boolean allow = slot == 47;
            if (!plugin.access().can(p, allow ? "allow" : "deny")) {
                plugin.send(p, "messages.no-permission");
                return;
            }
            plugin.store().setStatus(h.target, allow ? "FAIR" : "UNFAIR");
            openDetail(p, h.target, h.page);
        } else {
            ReportEntry r = h.reps.get(slot);
            if (r == null) {
                return;
            }
            if (!plugin.access().can(p, "replay")) {
                plugin.send(p, "messages.no-permission");
                return;
            }
            p.closeInventory();
            plugin.startReplay(p, r);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof Holder) {
            e.setCancelled(true);
        }
    }
}
