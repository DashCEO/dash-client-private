# RadiusVisualizer — player-relative item display

The supplied `Item_radius.java` is an older Minecraft/Function-register implementation. It renders a filled 360-segment horizontal circle and outline around the local player's interpolated position while a supported item is held. It does not observe placement, item activation, server metadata, captured players or a real server effect boundary.

The original uses obsolete `GlStateManager.pushMatrix`, fixed-function transforms, texture/blend/cull switches and an inherited tessellator/buffer. Its player is dereferenced before a null check. Mixed `&&`/`||` branches allow offhand conditions outside the intended player guard, and the rendering block is duplicated four times. Those APIs and unsafe branches are replaced by a single modern world-render path.

| Held item | Source display radius | Fill ARGB | Outline ARGB |
| --- | --- | --- | --- |
| Ender Eye | 10 | `0x2200FFFF` | `0x8800FFFF` |
| Sugar | 10 | `0x22FFFFFF` | `0x88FFFFFF` |
| Fire Charge | 10 | `0x22FF7F00` | `0x88FF7F00` |
| Phantom Membrane | 2 | `0x220000FF` | `0x880000FF` |

These vanilla item types exist in the target API. The values are preserved as **source display presets**, not verified FunTime mechanics. GUI descriptions make that distinction explicit.

## Integration

- Module ID/class: `com.dash.client.client.RadiusVisualizer`.
- Open **FT Helper → Radius** in either ClickGUI. Both views use the same module ID, `RadiusVisualizer`, retaining prior keybinds and configuration. There is no Render entry.
- The existing `com.dash.client.client.helper.RadiusVisualizer` remains unchanged. That helper has a different job: evidence/configuration-driven FTHelper areas.
- The existing optional keybind registry automatically adds `key.dash-client.module.radiusvisualizer`; default is unbound.
- The module starts disabled. Its 20 controls include the master toggle, measurement toggle, visibility, fill opacity, outline thickness and color for each item, and two adjustable scales.
- Both hands are checked safely. Source precedence is preserved: Ender Eye, Sugar, Fire Charge, Phantom Membrane. One highest-priority enabled match is rendered, including when that match is in the offhand. Hiding an item allows the other held item to match.
- Ender Eye (`minecraft:ender_eye`) and Sugar (`minecraft:sugar`) always draw a **10-block radius**. A diameter across the whole ring measures 20 blocks. Ender Pearls are excluded. Fire Charge and Phantom Membrane retain their adjustable scales of 0.1–3. Fill opacity ranges from 0 to 1, default `34/255`. Outline width ranges from 0.5 to 6, default 3. RGB is independently configurable and the source's `0x88` outline alpha is preserved.

## Measuring the ring

Enable **Виміряти радіус / Measure radius**, hold either item in either hand and look down in third person. A yellow marker shows the center and four spokes end on the rim. The readout uses the minimum and maximum horizontal distances measured from all 360 unique emitted rim vertices. The renderer skips the repeated closure point. Measurements are in world blocks before camera projection. Switch the diagnostic off to remove the markers and measurement overhead.

For Eye and Sugar, the renderer interpolates the player's feet from the same previous/current coordinates used by the Minecraft camera. It samples the supporting collision surface below the center and each of the 360 rim points. A 0.001-block depth offset avoids z-fighting. Only elevation follows the terrain. The horizontal X/Z radius stays 10 blocks, including during jumps and on slab edges. Fire Charge and Phantom Membrane retain their original height and scaling.

The previous plane floated 0.4 blocks above flat terrain for a standing player. A ray from a first-person eye height of 1.62 through that rim hit the ground roughly 13.28 blocks out, despite the rim's horizontal radius being 10. This is why the smoke test now intersects camera rays with the known surface of the isolated flat world, including a half slab. It also checks the vertices against the actual player position in both camera modes.

## Rendering and lifecycle

`WorldRenderEvents.AFTER_ENTITIES` adds a bounded 360-segment Gizmo with a filled triangle fan and outline. Unit-circle trigonometry, item previews and styles are cached. A tick-local cache reuses collision shapes for nearby points. Support sampling checks up to six vertical cells in loaded chunks and accepts a rise up to one block at the rim. If the ground is absent or unavailable, the ring falls back to its center height. The fill interpolates between the center and rim and can intersect irregular terrain. Minecraft owns camera transforms, depth/blend pipelines, batched buffers and GPU resource lifetime.

No circle is submitted without a world/player, with an uninitialized camera, while the module is disabled, or while Dash is paused. Each frame supplies world coordinates directly to Minecraft. The renderer applies the inverse camera transform once. There is no radius multiplier from FOV, GUI scale or frame size.

## Persistence

`config/dash-radius-visualizer.properties` stores the enabled state and individual settings. Writes use existing atomic `InventoryBindSupport.save`. Configs capture the twenty per-item properties under `radius.*` plus `radius.measure`. The existing module-state section captures the master enabled state. Previous Eye and Sugar scale values round-trip through the same format, while the renderer uses their fixed radii. Invalid boolean/integer syntax is rejected, numeric bounds are enforced and non-finite slider values return to safe defaults. Old profiles without `radius.*` leave these settings alone.

## Validation scope

The new module was compiled against the actual cached Minecraft 1.21.11/Fabric API using JDK 25 with `--release 21`. Full project compilation and the isolated real-game scenarios are coordinated by the main build process; only their actual completed results should be reported as passed.
