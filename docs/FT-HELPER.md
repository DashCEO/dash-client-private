# FT Helper

`FTHelper` is one passive module in the existing **FT Helper** category. Its controls use Dash's real settings UI and keybind dispatcher. TNT Timer remains its existing independent module.

## Recognition and diagnostics

`ItemDetector` reads the synchronized main-hand and off-hand ItemStacks: custom names, item names, Lore, attribute/enchantment components, custom model data and bounded custom data. A display name alone does not identify a special item. Built-in text hints are shown as **Candidate**, not as a verified server definition. Unknown properties remain Unknown.

Enable **Own-item diagnostics** and use `/dashhelper inspect` to display the observable metadata of your held items in local chat. No item is used, no inventory item is moved and no diagnostic data is uploaded. `/dashhelper reload` reloads the local registry.

Existing `config/dash-ft-items.json` definitions remain compatible. Rules require Lore or exact custom-data evidence. Mechanic values require a documented `source`; all selectors in a rule must match. The loader does not download item definitions. The **Server mode** field selects the local registry mode name for explicit `disabledModes` exclusions. Blank mode means Unknown; it does not assume that every mechanic is enabled on a server.

## Cooldowns

`CooldownTracker` receives the duration and group from Minecraft's actual server cooldown packet. A manual use attempt alone never starts a timer. For servers that do not send that packet, a timer can only start after a pending manual use and a matching literal activation message using an explicitly configured, sourced duration. Configure the confirmation text as a distinctive phrase; generic chat text is unsuitable.

Lore effect **duration** is not treated as a cooldown. Ready status is labeled **client state**, because a server may have additional hidden checks. Session timers and pending attempts clear on Pause, module disable, disconnect and world change. The clock is independent of a player's respawn tick counter. Timers are limited to 32 groups.

## World zones

`RadiusVisualizer` uses Minecraft's existing world Gizmo rendering, respecting depth. It supports filled circles/cylindrical outlines and filled boxes. Render distance, fill opacity, outline thickness and color are adjustable. Held stacks are inspected at most ten times per second and only when their components or registry revision change.

Trap and slab geometry can come from explicit, unambiguous Lore plus a known activation center, documented local rules, or the per-item controls. For manual geometry provide:

1. A source for the verified measurements.
2. Center: Player or Target block.
3. Shape: Circle or Box.
4. Radius for a circle, or Width and Depth for a box.
5. Height only when it is actually known; zero displays the known footprint.

Defaults do not invent FunTime radii, heights, cooldowns or projectile physics. If the center or footprint is unverified, the HUD says Unknown and no misleading zone is drawn. Server-modified projectile landing positions require a verified model and are not claimed as exact.

After a manual trap use with a known, block-aligned box footprint, green highlighting requires the client to observe newly completed walls on all four sides and a previously visible player still inside. Existing walls or mere proximity do not confirm a capture. This is an observed enclosure, not a hidden server-state query.

## HUD and persistence

`HelperHUD` uses the existing HUD layout, fonts, colors, opacity and editor. Its names, cooldown time, client-ready status, scale and opacity have real controls. Move it through the existing HUD editor. Helper settings live in `config/dash-helper.json` and are included in existing `/config save` and `/config load` profiles.

The legacy trap enabled flag, old profile enabled key and original keybind identity are preserved. The old files are retained. Only the new helper registers game events, avoiding duplicate trap overlays. Old helper classes remain unregistered compatibility source.

Settings use validated immutable snapshots and bounded background file I/O. Writes use a temporary file followed by atomic replacement where supported. Invalid settings/rules preserve current valid values and are reported in the normal log. Source, schema and array-size limits prevent unrestricted configuration growth.

## Validation

The production Java code builds using Minecraft 1.21.11, Fabric Loader 0.19.5, Java 25 and the existing dependencies. No new library is required.

From the project root, with Java 25 available:

```powershell
./gradlew.bat --offline --no-daemon --init-script validation/helper/classpath.init.gradle build helperValidationClasspath
./validation/helper/run.ps1
```

The direct harness tests the real production timer state machine and config/registry constructors without writing user settings. A separate isolated Minecraft fixture also passed actual rendering, UI, synchronized cooldown packet, Pause/Resume, resize and disconnect checks; see `FT-HELPER-VALIDATION.md`. Synthetic test geometry is explicitly marked as fixture data. FunTime-specific measurements and current public-server behavior still require an authorized observed server session.
