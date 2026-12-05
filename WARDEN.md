# Auto Warden

Manual chest collection for Minecraft 1.21.11 / Fabric Loader 0.19.5.

## Controls

- Open Dash → Utility / Player → **Auto Warden**. The settings button shows status and Start / Stop.
- `/warden start`, `/warden stop`, `/warden status`, `/warden menu`.
- `/autowarden` accepts the same subcommands.
- Starting is always manual. Saved profiles and reconnects do not start a job.

## Workflow

1. Search actual chest block states in loaded chunks within a 128-block sphere around the starting position. Block-entity tags are not required. If a pass is empty, retry for up to eight seconds while chunk updates arrive.
2. Try the nearest chest and a visible, walkable approach. Double chests are processed once.
3. Follow a background-computed walking route, stop within a conservative interaction distance, and visibly face the chest before opening. No teleporting, breaking or placing blocks.
4. Open the chest and transfer one stack at a time with Minecraft's native QUICK_MOVE method and its normal prediction hashes.
5. Treat local moves as tentative. After the batch, close/reopen the same chest once and verify its full server-provided chest and inventory snapshot before completing it. Server corrections stop further transfers instead of triggering blind retries.
6. Continue until no further accessible chests remain, or the inventory cannot accept more loot.
7. When full, close the chest, send `/spawn` once, wait 7.5 seconds and stop until the next manual start.

The final workflow reflects the requested change: **no shulker placement or deposit follows `/spawn`**.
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
- A server owns `/spawn`. A rejection stops with Error. If no substantial position/world change is observed after 7.5 seconds, the job stops with Error and preserves inventory. Observing a teleport is **not proof of the destination being Spawn**; no server-specific Spawn coordinates are assumed.
- The job is not resumed automatically after Pause. Start it manually again.

States: Idle, Searching, Moving, Looting, Returning, Completed, Error. `Storing` remains a reserved enum value from the initial specification, unused after the requested workflow change.

Runtime stage/error records use the normal Minecraft logger with the `Warden` prefix.
