package dev.ytgamerhps.report;

import java.util.List;
import java.util.Locale;

import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.event.node.NodeAddEvent;
import net.luckperms.api.event.node.NodeMutateEvent;
import net.luckperms.api.event.node.NodeRemoveEvent;
import net.luckperms.api.model.user.User;
import net.luckperms.api.node.Node;
import net.luckperms.api.node.NodeType;

/** Copies report.<command> permissions given with /lp into access.yml. */
final class LpHook {

    LpHook(ReportPlugin plugin) {
        LuckPerms lp = LuckPermsProvider.get();
        lp.getEventBus().subscribe(plugin, NodeAddEvent.class, e -> handle(plugin, e, e.getNode(), true));
        lp.getEventBus().subscribe(plugin, NodeRemoveEvent.class, e -> handle(plugin, e, e.getNode(), false));
    }

    private static void handle(ReportPlugin plugin, NodeMutateEvent e, Node node, boolean added) {
        if (!e.isUser() || node.getType() != NodeType.PERMISSION) {
            return;
        }
        String key = node.getKey().toLowerCase(Locale.ROOT);
        if (!key.startsWith("report.")) {
            return;
        }
        String sub = key.substring(7);
        List<String> keys = sub.equals("*") ? Access.KEYS : List.of(sub);
        if (!Access.KEYS.containsAll(keys)) {
            return;
        }
        User user = (User) e.getTarget();
        String name = user.getUsername();
        if (name == null) {
            return;
        }
        boolean grant = added && node.getValue();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            for (String k : keys) {
                plugin.access().setPlayer(k, name, grant);
            }
        });
    }
}
