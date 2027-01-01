package com.dash.client.client;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringDecomposer;

final class StaffList {
    private static final int MAX_NAMES = 5;
    private static final Pattern ROLE = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}_])(?:staff|owner|admin(?:istrator)?|mod(?:erator)?|helper|"
                    + "адмін(?:істратор)?|админ(?:истратор)?|модер(?:атор)?|стаж[её]р|куратор|хелпер)"
                    + "(?![\\p{L}\\p{N}_])");

    private static boolean enabled;
    private static ClientPacketListener lastConnection;
    private static List<String> visibleNames = List.of();
    private static int ticksUntilScan;

    private StaffList() {}

    static boolean isEnabled() { return enabled; }

    static void toggle() {
        enabled = !enabled;
        reset();
    }

    static void tick(Minecraft client) {
        if (SaveMode.isPaused()) return;
        var connection = client.getConnection();
        if (!enabled || connection == null || client.level == null) {
            reset();
            return;
        }
        if (lastConnection != connection) {
            reset();
            lastConnection = connection;
        }
        if (ticksUntilScan-- > 0) return;
        ticksUntilScan = 19;

        List<String> found = new ArrayList<>();
        for (PlayerInfo player : connection.getListedOnlinePlayers()) {
            String name = player.getProfile().name();
            if (hasStaffRole(player, name)) {
                found.add(name);
            }
        }
        found.sort(String.CASE_INSENSITIVE_ORDER);
        visibleNames = found;
    }

    private static boolean hasStaffRole(PlayerInfo player, String name) {
        var team = player.getTeam();
        if (team != null && ROLE.matcher(StringDecomposer.getPlainText(team.getPlayerPrefix())).find()) {
            return true;
        }
        Component display = player.getTabListDisplayName();
        if (display == null) return false;

        String label = StringDecomposer.getPlainText(display);
        int namePosition = label.indexOf(name);
        return namePosition > 0 && ROLE.matcher(label.substring(0, namePosition)).find();
    }

    static int height() { return DashHud.listHeight(Math.min(MAX_NAMES, visibleNames.size())); }

    static void draw(GuiGraphics g, Minecraft mc, int x, int y) {
        if (visibleNames.isEmpty() && HudSettings.hideEmpty()) return;
        var font = DashTypography.font(mc.font);
        int rows = Math.min(MAX_NAMES, visibleNames.size());
        var b = HudCanvas.begin(g,font,x,y,104,height(),1);
        b.header("Staff · " + visibleNames.size(), DashDashboardScreen.Icon.FRIEND,x,y,104,
                DashHud.rowHeight()*Math.max(1,rows));
        if (rows==0) b.text("–",x+7,y+DashHud.LIST_TOP,DashHud.MUTED);
        for (int i=0;i<rows;i++) {
            String name = NameProtect.mask(Component.literal(visibleNames.get(i))).getString();
            int top = y+DashHud.LIST_TOP+i*DashHud.rowHeight();
            b.icon(DashDashboardScreen.Icon.PLAYER,x+5,top-1,b.accent());
            b.text(DashHud.fit(font,name,82),x+17,top,DashHud.textColor());
        }
        b.flush();
    }

    static void reset() {
        visibleNames = List.of();
        lastConnection = null;
        ticksUntilScan = 0;
    }
}
