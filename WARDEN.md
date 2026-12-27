# Auto Warden

Manual chest collection for Minecraft 1.21.11 / Fabric Loader 0.19.5.

## Controls

- Open Dash → Player → **Auto Warden**. Set the return mode and optionally specify chest coordinates. The detailed settings screen shows progress and Start / Stop.
- **Movement smoothness** (0–100%, default 55%) waits for alignment before starting, turns gradually on clear level bends and coasts on sharper turns. W uses standard Minecraft input at every setting. Jumps, drops and manual stop retain their normal behavior.
- **Camera smoothness** (0–100%, default 65%) eases turns on the route and while facing chests, interpolating between ticks. Each slider can independently be set to 0% for its original behavior. Both values are saved in Dash profiles and `dash-warden.properties` and take effect on the next start.
- **Inventory full** collects while there are free inventory slots. **Chest count** also stops after 1–100 fully emptied, previously nonempty chests. In either mode a full inventory ends the run.
- Leave coordinates blank for automatic discovery. For an explicit list use `X Y Z; X Y Z` within the 96-character field. Only loaded chests in the starting area qualify. List order does not override nearest-first selection.
- `/warden start`, `/warden stop`, `/warden status`, `/warden menu`.
- `/autowarden` accepts the same subcommands.
- Starting is always manual. Saved profiles and reconnects do not start a job.

## Teach

1. In a world, choose **Auto Warden → Teach** or enter `/ai teach Warden`. The aliases `/ai teach Auto warden` and `/ai teach AutoWarden` do the same thing. These commands and `/ai stop` stay on the client.
2. The first recording uses Teach1. Later sessions ask whether to add examples to an existing style, resume its draft, or create another style. Opening the chooser stops an active Warden route. Cancelling does not start recording or resume the route.
3. Walk and turn by hand. Show an open area, a corridor with walls on both sides, a jump onto a one-block rise, and a stop before a chest. Open the chest to confirm the approach. Taking items is optional. Passing by or trying a blocked chest does not teach an opening.
4. Finish with `/ai stop` or switch off **Teach**. The saved style is selected automatically under **Movement style**. Auto Warden remembers that choice across restarts until you save a different lesson or choose another style. Select **Manual** to restore the two sliders. Saving a style never starts a route.

When upgrading from 1.0.49, a single unfinished Teach1 with no previous style preference is backed up as `Teach1.properties.bak`, saved and selected automatically. New interruptions stay as drafts. If a write fails, resume the draft and retry `/ai stop`. If only the selection failed, choose the saved style in the menu.

Teach stores local measurements in `config/dash-warden-teach/TeachN.properties`. The short pre-click history exists only in memory. Styles contain no chat, raw key history or route coordinates. The ordinary coordinates setting for a manual chest list is separate. The navigator adapts the style to the current route and to the space available for turning.

### What a style learns

- Turns are grouped by terrain and angle. Eight phases capture when the player speeds up or slows down during a turn and how the camera tilts along the way. Teach also measures the usual viewing angle while walking.
- On clear, level ground the navigator can look ahead along the path and combine normal movement keys while turning. Narrow crossings, corners, ledges and obstructions limit this behavior. Demonstrate walking, sprinting, diagonal turns, repeated running jumps and braking where appropriate.
- When an actual chest opens, Teach records the approach distance, aim height, how early the camera turned and how long the player looked at the chest before clicking. Playback still checks the live line of sight, the crosshair hit and reach. A blocked chest cannot be forced open.
- Existing styles keep their names, examples and selection. Versions before 1.0.51 did not record turn phases or the full approach timing. To add those measurements, choose `/ai teach Warden` → **TeachN · Add examples**, demonstrate a few turns and chest openings, then enter `/ai stop`.

Only actions with examples are learned. Missing actions use normal controls. Dash's automatic sprint yields during recording. Switch off Aim Assist and Packet Fly to record manual movement. Menus, loss of focus, position corrections and assisted movement interrupt sampling. An empty lesson does not create or replace a style.

The client checkpoints new examples every 100 ticks and on world exit. An unfinished lesson stays separate from the last saved style. After an interruption, enter `/ai stop` while idle in a world to choose **Save and select** for a draft. To continue teaching, choose **Resume draft** through `/ai teach Warden`. A forced shutdown may lose examples since the latest checkpoint. Dash profiles remember the selected slot. They do not export training data. A missing slot falls back to Manual.

## Workflow

1. Search chest block states in loaded chunks within a fixed 128-block sphere around the starting position. Block-entity tags are optional. The centre stays fixed while the player walks.
2. Check both halves of a double chest as one container. Walls and floors do not exclude a chest from discovery. Look for a standing position with a clear line of sight to one of several points on the chest.
3. Follow a background-computed walking route, stop within a conservative interaction distance, and visibly face the chest before opening. No teleporting, breaking or placing blocks.
4. Open each chest once. Collect a batch of up to 54 stacks using vanilla QUICK_MOVE, then move loot from previously empty hotbar slots to free main inventory slots using SWAP. Existing tools stay in place. If the main inventory is full, extra loot can remain in the hotbar.
5. Keep the same menu open while checking the final slot contents after a synchronized snapshot or a vanilla statistics round trip. The statistics response orders earlier corrections on a vanilla server. No statistics are read. A server that silently ignores inventory actions without resynchronizing cannot be verified by the client.
6. Only count chests whose contents were actually collected in full. Remember both halves of each confirmed empty chest until the next manual start. Recompute the nearest remaining target after every chest.
7. In automatic mode, walk to accessible sectors when the current list is exhausted. Continue scanning during the walk. New targets take priority. At the end of a tour, retry failed approaches and repeat the tour with the same count and empty-chest history. At 3/5 the job keeps looking for the other two chests until stopped or the inventory fills.
8. At the selected limit or when the inventory fills, immediately close the menu and release movement. Send `/spawn` once on the first client tick at least **31 seconds after the last confirmed chest opened**. Transfer time counts toward the delay. A full inventory at startup has no chest timer and triggers an immediate return. Stop cancels a pending command. A new job requires a manual start.

Overflow stays in the chest; existing inventory contents are never dropped or overwritten.
With explicit coordinates, the list is finite. If no requested chest appears, the initial scan allows up to eight seconds for chunk updates. Exhausting the list below the count limit ends the run without sending `/spawn` unless the inventory is full.

## Safety and limitations

- Only chunks already supplied by Minecraft can be inspected; the module does not request hidden or unloaded chests.
- Discovery reads section palettes incrementally with a 2 ms / 4096-work-step tick budget. Patrol probes up to 96 potential standing locations per tick. Each new scan during exploration starts at least 500 ms after the previous scan finished.
- Walking supports solid ground, broad slabs, one-block ascents and drops of at most two blocks. Liquids and hazardous footing are rejected.
- World reads and game interactions remain on the Minecraft thread; bounded terrain capture feeds a cancellable background A* task.
- For a blocked crossing, stalled walking or a lost opening angle, the navigator tries one alternative approach to the same chest. It excludes the failed crossing from the new path. If that fails, both halves are deferred until the next patrol. Blocked lids and unconfirmed transfers are deferred immediately. Only loaded and reachable terrain can be traversed. The patrol cannot guarantee access to sealed rooms.
- Opening an unrelated screen, losing focus, death, disconnect, manual Stop or Dash Pause stops the job and releases movement input.
- Other inventory/combat automation yields while Warden owns the operation; its saved preferences are not changed.
- The server handles `/spawn`. Completion reports dispatch of the command. The module never retries it or assumes a teleport succeeded.
- The job is not resumed automatically after Pause. Start it manually again.

The job moves between Idle, Searching, Exploring, Moving, Looting, WaitingSpawn, Completed and Error.

Runtime stage/error records use the normal Minecraft logger with the `Warden` prefix.

The optional test flag `-PdashCancelOnly` runs the search and transfer cancellation scenarios separately.

Run `gradlew.bat -I validation/warden-use/warden-use.init.gradle -PdashGameJava21 noSlowChecks runRtxSafeClient` for a fresh integrated-server test with multiplayer disabled. Check the log for both `NO_SLOW PASS` and `WARDEN_USE SUCCESS`. The fixture measures the interval from menu opening to command receipt on its own server without teleporting. It checks the 128-block boundary at full scale and uses a 12-block walking circuit for the three-tour test. Add `-PdashWalkOnly` for just the No Slow checks.

For navigation regressions, add `-PdashRouteOnly` to the isolated game command. A fresh platform covers open ground, stairs, a thin obstruction between two valid standing positions, immediate server corrections and delayed returns after the player reaches the next cell. Each course runs with movement/camera at 65/70, 0/70, 65/0, 0/0 and 100/100. The integrated server supplies corrections only in the last two courses. Minecraft applies each correction normally. After repeated returns to the same crossing, the navigator uses its one alternate route attempt from the corrected position.

Use `-PdashRouteOnly -PdashDetours` for moving obstructions, cancellation, alternate approaches, deferral, patrol return and finite coordinate lists. Check for `WARDEN_USE ROUTE SUCCESS` on each run.

Run `gradlew.bat -I validation/warden-use/warden-use.init.gradle -PdashGameJava21 -PdashTeach runRtxSafeClient` to exercise Teach on a fresh platform. The test sends all three commands through the chat screen, compares Manual and Teach1, verifies Teach2 on a raised corridor, and disconnects during training. Wait for `WARDEN_USE TEACH SUCCESS`. Repeat with `-PdashTeachRestore=smoke-<UUID>` using that run's directory name under `validation/warden-use/run`. The second client starts in a new directory with copies of the test settings and the two profiles and must wait for the user's choice before resuming the draft.

For a separate three-chest course, run `gradlew.bat -I validation/warden-use/warden-use.init.gradle -PdashGameJava21 -PdashPlayback=smoke-<UUID> runRtxSafeClient` with the original Teach run's directory name. It copies only the module settings and the selected style from the isolated test world. The course measures travel, stops during navigation, camera motion and the use of lateral movement and sprint. It requires three distinct successful openings, collection of all three items, finite camera angles and released inputs at the end. Check for `WARDEN_USE PLAYBACK SUCCESS`.
