package com.dash.client.client;

import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import static com.dash.client.client.WardenUseSmoke.*;

/** Run only in the smoke harness' fresh integrated flat world. */
final class WardenDetourChecks {
    private enum Scenario { CANCEL_RETRY, SIDE_PATH, NEXT_CHEST, ONLY_CHEST, MANUAL_CLOSED }
    private static final Scenario[] CASES = Scenario.values();
    private BlockPos start, first, second;
    private int index, ticks, deferredAt, cancelledAt;
    private boolean pillar, sealed, reopened, passedSide;

    boolean tick(Minecraft mc) throws Exception {
        Scenario scenario = CASES[index];
        boolean auto = scenario == Scenario.NEXT_CHEST || scenario == Scenario.ONLY_CHEST;
        if (++ticks == 1) {
            server(mc, () -> {
                var p = player(mc);
                if (start == null) start = p.blockPosition().above(10);
                var level = p.level();
                for (int x = -11; x <= 10; x++) for (int z = -4; z <= 4; z++) {
                    level.setBlock(start.offset(x, -1, z), Blocks.STONE.defaultBlockState(), 3);
                    for (int h = 0; h <= 3; h++)
                        level.setBlock(start.offset(x, h, z), Blocks.AIR.defaultBlockState(), 3);
                }
                first = start.east(9);
                second = start.west(10);
                placeLoot(p, scenario == Scenario.NEXT_CHEST ? List.of(first, second) : List.of(first));
                p.teleportTo(level, start.getX() + .5, start.getY(), start.getZ() + .5, Set.of(), -90, 0, false);
            });
            return false;
        }
        if (ticks < 15) return false;
        if (ticks == 15) {
            WardenSettings.setMode(0);
            WardenSettings.setCoordinates(auto ? "" : first.getX() + " " + first.getY() + " " + first.getZ());
            WardenSettings.setMovementSmoothness(65);
            WardenSettings.setCameraSmoothness(70);
            WardenModule.start(mc, 4);
            check(WardenModule.isRunning() && WardenModule.retryCount() == 0 && !WardenModule.isDeferred(first),
                    "Dirty start " + scenario);
            return false;
        }
        int retries = WardenModule.retryCount(), rounds = WardenModule.completedRounds();
        int skipped = WardenModule.skippedCount(), collected = WardenModule.lootedCount();
        check(ticks < (scenario == Scenario.ONLY_CHEST ? 850 : 360),
                "Timed out " + scenario + " " + WardenModule.detail());
        check(WardenModule.state() != WardenModule.State.WaitingSpawn && retries <= 1 && skipped <= 1,
                "Duplicate retry/skip or early spawn " + scenario);
        if (cancelledAt != 0) {
            assertStopped(mc);
            if (ticks - cancelledAt < 10) return false;
            return finish(mc, scenario);
        }

        // Make the straight path stale after A* and after walking has started.
        BlockPos step = WardenModule.nextWaypoint();
        if (!pillar && step != null && step.getX() >= start.getX() + 2) {
            check(step.getZ() == start.getZ() && step.getY() == start.getY() - 1, "Unexpected first route");
            wall(mc, 0, true);
            pillar = true;
        }
        if (retries == 1 && scenario == Scenario.CANCEL_RETRY) {
            check(pillar && skipped == 0 && collected == 0, "Retry consumed chest before cancellation");
            WardenModule.stop(mc);
            assertStopped(mc);
            cancelledAt = ticks;
            return false;
        }
        if (retries == 1 && !sealed && scenario != Scenario.SIDE_PATH && step != null) {
            // A second live obstruction closes every alternative after replanning.
            check(pillar && mc.player.getX() < start.getX() + 4, "Too late to seal alternative");
            wall(mc, 4, true);
            sealed = true;
        }
        if (scenario == Scenario.SIDE_PATH) {
            if (mc.player.getBlockX() == start.getX() + 4 && mc.player.getBlockZ() != start.getZ())
                passedSide = true;
            if (collected == 1) {
                check(pillar && passedSide && retries == 1 && skipped == 0, "Failed to use side path");
                assertChest(mc, first, true);
                return finish(mc, scenario);
            }
        } else if (scenario == Scenario.MANUAL_CLOSED && !WardenModule.isRunning()) {
            check(sealed && retries == 1 && skipped == 1 && collected == 0 && rounds == 0
                    && WardenModule.state() == WardenModule.State.Error, "Manual list did not finish cleanly");
            assertChest(mc, first, false);
            return finish(mc, scenario);
        } else if (auto && skipped == 1) {
            check(sealed && retries == 1, "Skipped without exhausting the alternative");
            if (deferredAt == 0) {
                check(collected == 0 && WardenModule.processedCount() == 0, "False collection on failed approach");
                deferredAt = ticks;
            }
            if (rounds == 0) check(WardenModule.isDeferred(first), "Scanner cleared deferral early");
            if (scenario == Scenario.NEXT_CHEST && collected == 1) {
                check(rounds == 0 && WardenModule.processedCount() == 1, "Lost the queued chest");
                assertChest(mc, first, false);
                assertChest(mc, second, true);
                return finish(mc, scenario);
            }
            if (scenario == Scenario.ONLY_CHEST) {
                if (rounds == 0) {
                    check(WardenModule.state() == WardenModule.State.Exploring && collected == 0,
                            "Unavailable chest retried on a scanner pass");
                    if (!reopened && ticks - deferredAt >= 35) {
                        wall(mc, 4, false);
                        reopened = true;
                    }
                } else {
                    check(reopened && !WardenModule.isDeferred(first), "Deferral not released on next tour");
                    if (collected == 1) {
                        check(rounds == 1 && WardenModule.processedCount() == 1, "Incorrect count after return");
                        assertChest(mc, first, true);
                        return finish(mc, scenario);
                    }
                }
            }
        }
        check(WardenModule.isRunning(), "Unexpected stop " + scenario + " " + WardenModule.detail());
        return false;
    }

    private void wall(Minecraft mc, int halfWidth, boolean solid) throws Exception {
        server(mc, () -> {
            var level = player(mc).level();
            var block = solid ? Blocks.STONE : Blocks.AIR;
            for (int z = -halfWidth; z <= halfWidth; z++) for (int h = 0; h <= 2; h++)
                level.setBlock(start.offset(4, h, z), block.defaultBlockState(), 3);
        });
    }

    private void assertChest(Minecraft mc, BlockPos pos, boolean empty) throws Exception {
        server(mc, () -> check(player(mc).level().getBlockEntity(pos) instanceof ChestBlockEntity chest
                && chest.isEmpty() == empty, "Wrong server inventory at " + pos));
    }

    private void assertStopped(Minecraft mc) {
        check(!WardenModule.isRunning() && !WardenModule.isDeferred(first)
                && WardenModule.navigationStatus() == WardenNavigator.Status.IDLE
                && WardenModule.nextWaypoint() == null && !mc.options.keyUp.isDown()
                && !mc.options.keyJump.isDown(), "Navigation state or keys leaked after stop");
    }

    private boolean finish(Minecraft mc, Scenario scenario) {
        System.out.printf("DETOUR_PASS %s ticks=%d retries=%d skipped=%d loot=%d rounds=%d%n",
                scenario, ticks, WardenModule.retryCount(), WardenModule.skippedCount(),
                WardenModule.lootedCount(), WardenModule.completedRounds());
        WardenModule.stop(mc);
        assertStopped(mc);
        ticks = deferredAt = cancelledAt = 0;
        pillar = sealed = reopened = passedSide = false;
        return ++index == CASES.length;
    }
}
