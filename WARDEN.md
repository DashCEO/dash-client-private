# Auto Warden

Manual chest collection for Minecraft 1.21.11 / Fabric Loader 0.19.5.

## Controls

- Open Dash → Player → **Auto Warden**. Set the return mode and optionally specify chest coordinates. The detailed settings screen shows progress and Start / Stop.
- **Inventory full** collects while there are free inventory slots. **Chest count** also stops after 1–100 fully emptied, previously nonempty chests. In either mode a full inventory ends the run.
- Leave coordinates blank for automatic discovery. For an explicit list use `X Y Z; X Y Z` within the 96-character field. Only loaded chests in the starting area qualify. List order does not override nearest-first selection.
- `/warden start`, `/warden stop`, `/warden status`, `/warden menu`.
- `/autowarden` accepts the same subcommands.
- Starting is always manual. Saved profiles and reconnects do not start a job.

## Workflow

1. Search actual chest block states in loaded chunks within a 128-block sphere around the starting position. Block-entity tags are not required. If a pass is empty, retry for up to eight seconds while chunk updates arrive.
2. Check both halves of a double chest as one container. Search uses coordinates regardless of walls and floors. Find a reachable standing position with a clear interaction line using one multi-goal route search.
3. Follow a background-computed walking route, stop within a conservative interaction distance, and visibly face the chest before opening. No teleporting, breaking or placing blocks.
4. Open each chest once. Collect a batch of up to 54 stacks using vanilla QUICK_MOVE, then move loot from previously empty hotbar slots to free main inventory slots using SWAP. Existing tools stay in place. If the main inventory is full, extra loot can remain in the hotbar.
5. Keep the same menu open while checking the final slot contents after a synchronized snapshot or a vanilla statistics round trip. The statistics response orders earlier corrections on a vanilla server. No statistics are read. A server that silently ignores inventory actions without resynchronizing cannot be verified by the client.
6. Skip inaccessible, failed or already empty chests when counting. Recompute the nearest remaining target after every chest. Check for newly loaded chunks before finishing.
7. On reaching the selected count or filling the inventory, close the menu, release movement, issue `/spawn` once and stop immediately. No further actions run until a new manual start.

Overflow stays in the chest; existing inventory contents are never dropped or overwritten.
If the available loaded chests are exhausted first, the job stops with the collected items in the inventory.

## Safety and limitations

- Only chunks already supplied by Minecraft can be inspected; the module does not request hidden or unloaded chests.
- Discovery reads section palettes incrementally with a 2 ms / 4096-work-step tick budget. The settings screen shows the number found; empty-search errors include chunk counts, and inaccessible-chest errors are reported separately.
- Walking supports solid ground, broad slabs, one-block ascents and drops of at most two blocks. Liquids and hazardous footing are rejected.
- World reads and game interactions remain on the Minecraft thread; bounded terrain capture feeds a cancellable background A* task.
- Protected/blocked containers, changed routes and unconfirmed transfers are logged and skipped or stopped without repeated clicks.
- Opening an unrelated screen, losing focus, death, disconnect, manual Stop or Dash Pause stops the job and releases movement input.
- Other inventory/combat automation yields while Warden owns the operation; its saved preferences are not changed.
- The server handles `/spawn`. Completion reports dispatch of the command. The module never retries it or assumes a teleport succeeded.
- The job is not resumed automatically after Pause. Start it manually again.

The job moves between Idle, Searching, Moving, Looting, Completed and Error.

Runtime stage/error records use the normal Minecraft logger with the `Warden` prefix.

Run `gradlew.bat -I validation/warden-use/warden-use.init.gradle -PdashGameJava21 runRtxSafeClient` for a fresh integrated-server test with multiplayer disabled. Check the log for both `NO_SLOW PASS` and `WARDEN_USE SUCCESS`. The fixture registers a server-side test command to count invocations of `/spawn` without teleporting.
