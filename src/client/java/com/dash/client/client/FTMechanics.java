package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.world.scores.PlayerTeam;

/** Bounded observations of text already delivered by the server, never a server-state guess. */
final class FTMechanics {
    record Observation(FTItemRegistry.Kind kind, String value, String source, long observedAt) {}
    private static final int MAX_OBSERVATIONS = 16;
    private static final long HISTORY_NANOS = 120_000_000_000L;
    private static final Pattern MINE = Pattern.compile("(?iu)(?:шахт|автошахт|\\bmine\\b)");
    private static final Pattern DUNGEON = Pattern.compile("(?iu)(?:данж|подземель|підземел|dungeon)");
    private static final Pattern KEY = Pattern.compile("(?iu)(?:ключ|\\bkey\\b|\\bkeys\\b)");
    private static final Pattern CHEST = Pattern.compile("(?iu)(?:сундук|скрин|тайник|\\bchest\\b)");
    private static final Pattern MODIFIER = Pattern.compile("(?iu)(?:модификатор|модифікатор|modifier|множител|множник)");
    private static final Pattern EVENT = Pattern.compile("(?iu)(?:ивент|івент|событи|поді[яї]|\\bevent\\b|метеорит|маяк убийц|вулкан|смертельн.*сундук)");
    private static final ArrayDeque<Observation> HISTORY = new ArrayDeque<>();
    private static List<Observation> sidebar = List.of();

    private FTMechanics() {}

    static void onMessage(String message, boolean overlay) {
        if (SaveMode.isPaused() || !tracking()) return;
        Minecraft client = Minecraft.getInstance();
        if (client.level == null || client.player == null || client.getConnection() == null) return;
        String line = clean(message);
        FTItemRegistry.Kind kind = classify(line);
        if (kind == FTItemRegistry.Kind.UNKNOWN || !wanted(kind)) return;
        String source = overlay ? "Action bar" : "Server message";
        HISTORY.removeIf(entry -> entry.source().equals(source) && entry.value().equals(line));
        while (HISTORY.size() >= MAX_OBSERVATIONS) HISTORY.removeFirst();
        HISTORY.addLast(new Observation(kind, line, source, System.nanoTime()));
        FTHelper.invalidate();
    }

    static void tick(Minecraft client) {
        if (!tracking() || SaveMode.isPaused() || client.level == null) { clear(); return; }
        long now = System.nanoTime();
        HISTORY.removeIf(entry -> now - entry.observedAt() > HISTORY_NANOS);
        var scoreboard = client.level.getScoreboard();
        var objective = visibleSidebar(client);
        if (objective == null) { sidebar = List.of(); return; }
        List<Observation> visible = new ArrayList<>();
        observeSidebar(visible, objective.getDisplayName().getString(), now);
        // Match the same fifteen highest visible entries that vanilla's sidebar displays.
        List<PlayerScoreEntry> scores = scoreboard.listPlayerScores(objective).stream()
                .filter(entry -> !entry.isHidden())
                .sorted(Comparator.comparingInt(PlayerScoreEntry::value).reversed()
                        .thenComparing(PlayerScoreEntry::owner, String.CASE_INSENSITIVE_ORDER))
                .limit(15).toList();
        for (var score : scores) {
            Component name = score.display() == null ? score.ownerName() : score.display();
            var rendered = PlayerTeam.formatNameForTeam(scoreboard.getPlayersTeam(score.owner()), name);
            observeSidebar(visible, rendered.getString(), now);
        }
        sidebar = List.copyOf(visible);
    }

    /** Uses exactly the team-color override and fallback selected by vanilla's sidebar renderer. */
    static Objective visibleSidebar(Minecraft client) {
        if (client.level == null || client.player == null) return null;
        var scoreboard = client.level.getScoreboard();
        var team = scoreboard.getPlayersTeam(client.player.getScoreboardName());
        Objective selected = null;
        if (team != null) {
            DisplaySlot teamSlot = DisplaySlot.teamColorToSlot(team.getColor());
            if (teamSlot != null) selected = scoreboard.getDisplayObjective(teamSlot);
        }
        return selected != null ? selected : scoreboard.getDisplayObjective(DisplaySlot.SIDEBAR);
    }

    private static void observeSidebar(List<Observation> result, String raw, long now) {
        String line = clean(raw);
        var kind = classify(line);
        if (kind != FTItemRegistry.Kind.UNKNOWN && wanted(kind)) result.add(new Observation(kind, line, "Scoreboard", now));
    }

    static List<String> lines(FTSettings.Feature feature) {
        boolean mines = feature == FTSettings.Feature.MINES_DUNGEONS;
        List<String> result = new ArrayList<>();
        for (Observation observation : sidebar) {
            if (isMine(observation.kind()) == mines) result.add(observation.source() + " · " + observation.value());
        }
        var descending = HISTORY.descendingIterator();
        while (descending.hasNext() && result.size() < 12) {
            Observation observation = descending.next();
            if (isMine(observation.kind()) == mines) {
                String value = observation.source() + " · " + observation.value();
                if (!result.contains(value)) result.add(value);
            }
        }
        if (!result.isEmpty()) result.add(text("Рядки сервера; місце та прихований стан: Unknown",
                "Строки сервера; место и скрытое состояние: Unknown",
                "Server text; position and hidden state: Unknown"));
        return List.copyOf(result);
    }

    static FTItemRegistry.Kind classify(String message) {
        if (MINE.matcher(message).find()) return FTItemRegistry.Kind.MINE;
        if (DUNGEON.matcher(message).find()) return FTItemRegistry.Kind.DUNGEON;
        if (MODIFIER.matcher(message).find()) return FTItemRegistry.Kind.MODIFIER;
        if (EVENT.matcher(message).find()) return FTItemRegistry.Kind.EVENT;
        if (KEY.matcher(message).find()) return FTItemRegistry.Kind.KEY;
        if (CHEST.matcher(message).find()) return FTItemRegistry.Kind.CHEST;
        return FTItemRegistry.Kind.UNKNOWN;
    }

    private static boolean isMine(FTItemRegistry.Kind kind) {
        return kind == FTItemRegistry.Kind.MINE || kind == FTItemRegistry.Kind.DUNGEON;
    }
    private static boolean wanted(FTItemRegistry.Kind kind) {
        return FTSettings.enabled(isMine(kind) ? FTSettings.Feature.MINES_DUNGEONS : FTSettings.Feature.EVENTS);
    }
    private static boolean tracking() {
        return FTSettings.enabled(FTSettings.Feature.EVENTS) || FTSettings.enabled(FTSettings.Feature.MINES_DUNGEONS);
    }
    static void clear() { HISTORY.clear(); sidebar = List.of(); }
    private static String clean(String input) {
        if (input == null) return "";
        String bounded = input.substring(0, Math.min(input.length(), 512));
        String plain = FunTimeAuction.plain(bounded).replaceAll("[\\p{Cc}]", " ").strip();
        return plain.substring(0, Math.min(plain.length(), 220));
    }
}
