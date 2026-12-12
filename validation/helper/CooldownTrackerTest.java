import com.dash.client.client.helper.CooldownTracker;

/** Direct tests of the production state machine. No Minecraft instance or server is simulated. */
public final class CooldownTrackerTest {
    private static int checks;
    private static void require(boolean condition, String description) {
        checks++;
        if (!condition) throw new AssertionError(description);
    }

    public static void main(String[] args) {
        var tracker = new CooldownTracker();
        tracker.observeUse("trap", "Trap", "TRAP", 10);
        require(tracker.active(10).isEmpty(), "A use attempt must not fabricate a cooldown");
        require(tracker.pending(10) != null, "Manual use may wait for confirmation");
        require(!tracker.confirmMessage("activated", "activated", 30, "", 11), "An undocumented duration must be rejected");
        require(!tracker.confirmMessage("another message", "activated", 30, "verified local definition", 11), "Unrelated messages must not confirm a use");
        require(!tracker.confirmMessage("activated", "activated", Double.NaN, "verified", 11), "NaN durations must be rejected");
        require(!tracker.confirmMessage("activated", "activated", -1, "verified", 11), "Negative durations must be rejected");
        require(!tracker.confirmMessage("activated", "activated", 86401, "verified", 11), "Unbounded durations must be rejected");
        require(tracker.confirmMessage("trap activated successfully", "activated", 7.5, "verified local definition", 12), "A pending use and an explicit confirmation may start the configured timer");
        var timer = tracker.active(12).getFirst();
        require(timer.endTick() == 162, "Fractional seconds must convert to game ticks");
        require(CooldownTracker.remainingSeconds(timer, 32) == 6.5, "Remaining time must decrease monotonically");
        require(tracker.pending(13) == null, "Confirmation must consume the pending attempt");
        require(tracker.active(162).isEmpty(), "A timer must expire at its end tick");
        tracker.observeUse("trap", "Trap", "TRAP", 200);
        require(!tracker.confirmMessage("activated", "activated", 10, "verified", 301), "An old attempt must not confirm unrelated later activity");
        require(tracker.pending(301) == null, "Expired pending attempts must clear");
        tracker.confirmServer("trap", "Trap", 90, 400);
        require(tracker.active("trap", 400), "A server cooldown packet is authoritative without a local use event");
        require(tracker.active(400).getFirst().endTick() == 490, "Use the exact duration supplied by the server");
        tracker.confirmServer("trap", "Trap", 10, 405);
        require(tracker.active(405).getFirst().endTick() == 415, "A server correction must replace the existing timer");
        tracker.confirmServer("trap", "Trap", 0, 406);
        require(tracker.active(406).isEmpty(), "A server clear must remove the timer");
        tracker.observeUse("other", "Other", "UNKNOWN", 500);
        require(tracker.pending(500) == null, "Unrecognized items cannot create pending helper actions");
        for (int n = 0; n < 100; n++) tracker.confirmServer("group" + n, "Known item", 100, 500);
        require(tracker.active(500).size() == 32, "Remote input must not grow the timer map without bound");
        require(!tracker.active("group0", 500), "The oldest bounded entry must be evicted");
        tracker.observeUse("trap", "Trap", "TRAP", 500);
        tracker.confirmMessage("activated", "activated", 10, "verified", 500);
        require(tracker.active(500).size() == 32, "Message-confirmed timers must share the same memory bound");
        tracker.clear();
        require(tracker.active(500).isEmpty() && tracker.pending(500) == null, "Pause/disconnect must clear all session state");
        System.out.println("CooldownTracker: " + checks + " assertions passed");
    }
}
