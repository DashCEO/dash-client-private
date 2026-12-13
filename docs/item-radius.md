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
- Dashboard category: **Render**, using the existing module registry. The legacy Dash tab remains **Visuals** as with the other Render entries; no separate module/category framework is introduced.
- The existing `com.dash.client.client.helper.RadiusVisualizer` remains unchanged. That helper has a different job: evidence/configuration-driven FTHelper areas.
- The existing optional keybind registry automatically adds `key.dash-client.module.radiusvisualizer`; default is unbound.
- The module starts disabled. There are 21 real GUI controls: master enable and show/radius scale/fill opacity/outline thickness/color for each of the four item types.
- Both hands are checked safely. Source precedence is preserved: Ender Eye, Sugar, Fire Charge, Phantom Membrane. One highest-priority enabled match is rendered, including when that match is in the offhand. Hiding an item allows the other held item to match.
- Radius scale: 0.1–3. Fill opacity: 0–1, default `34/255`. Outline width: 0.5–6, default 3. RGB is independently configurable; the source's `0x88` outline alpha is preserved.

The production renderer uses the same `preview()` parameters and `interpolatedCenter()` coordinates exposed by the module. The latter interpolates old/current player XYZ, then applies the source offset `player height - 1.4`. No target block or camera yaw is used to infer a placement point. The source's yaw rotation is redundant for a circular shape and is not carried into the new world matrix.

## Rendering and lifecycle

`WorldRenderEvents.AFTER_ENTITIES` adds a bounded 360-segment Gizmo with a filled triangle fan and outline. Unit-circle trigonometry, item previews and styles are cached. Only the active ring's translated world vertices are submitted. Minecraft owns camera transforms, depth/blend pipelines, batched buffers and GPU resource lifetime; the module performs no direct OpenGL state mutations and allocates no GPU resources.

There is no cross-world geometry history to clear. No circle is submitted without a world/player, with an uninitialized camera, while the module is disabled, or while Dash is paused. Existing PauseManager, movement, combat, HUD and renderer engines are not changed. The source remains world-relative through normal camera rotation, window resize and GUI scale changes.

## Persistence

`config/dash-radius-visualizer.properties` stores the enabled state and individual settings. Writes use existing atomic `InventoryBindSupport.save`. Configs capture/apply the twenty per-item properties under `radius.*`; the existing module-state section captures the master enabled state. Invalid boolean/integer syntax is rejected, numeric bounds are enforced and non-finite slider values return to safe defaults. Old profiles without `radius.*` leave these settings alone.

## Validation scope

The new module was compiled against the actual cached Minecraft 1.21.11/Fabric API using JDK 25 with `--release 21`. Full project compilation and the isolated real-game scenarios are coordinated by the main build process; only their actual completed results should be reported as passed.
