package com.dash.client.client;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.phys.Vec3;
import static com.dash.client.client.WardenUseSmoke.*;

/** Isolated survival movement. Fixture changes happen on the integrated server only. */
final class WardenRouteChecks {
    private static final int[][] SETTINGS = {{65,70}, {0,70}, {65,0}, {0,0}, {100,100}};
    private int index, ticks, collisions, stalled, longest, reduced, jumps, reversals, before;
    private BlockPos start, chest;
    private Vec3 last, delta;
    private boolean active;
    private long lastTick;
    private int kind() { return index / SETTINGS.length; }

    boolean tick(Minecraft mc) throws Exception {
        var p = mc.player;
        int[] controls = SETTINGS[index % SETTINGS.length];
        if (++ticks == 1) {
            server(mc, () -> {
                var sp = player(mc);
                if (start == null) start = sp.blockPosition().above(8);
                var level = sp.level();
                for (int x = -13; x <= 3; x++) for (int z = -4; z <= 8; z++) {
                    level.setBlock(start.offset(x,-1,z), Blocks.STONE.defaultBlockState(),3);
                    for (int h = 0; h <= 3; h++)
                        level.setBlock(start.offset(x,h,z), Blocks.AIR.defaultBlockState(),3);
                }
                chest = start.offset(-7,0,5);
                if (kind() == 1) {
                    for (int x = -13; x <= -1; x++) {
                        for (int z : new int[]{-1,1}) for (int h=0;h<=3;h++)
                            level.setBlock(start.offset(x,h,z),Blocks.STONE.defaultBlockState(),3);
                        if (x < -4) level.setBlock(start.offset(x,0,0), Blocks.STONE.defaultBlockState(),3);
                    }
                    level.setBlock(start.offset(-4,0,0),Blocks.STONE_STAIRS.defaultBlockState()
                            .setValue(StairBlock.FACING,Direction.WEST),3);
                    chest = start.offset(-10,1,0);
                }
                if (kind() == 2) {
                    // A thin vertical face between two valid cell centres. An endpoint-only
                    // collision test misses this face. The parallel lane is entirely open.
                    for (int y=0;y<2;y++) level.setBlock(start.offset(-3,y,0),
                            Blocks.IRON_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN,true)
                                    .setValue(TrapDoorBlock.FACING,Direction.WEST),2);
                    chest = start.offset(-10,0,0);
                }
                if (kind()>=3) chest = start.offset(-10,0,0);
                placeLoot(sp,List.of(chest));
                sp.teleportTo(level,start.getX()+.65,start.getY(),start.getZ()+.29,Set.of(),90,0,false);
            });
            return false;
        }
        if (ticks < 15) return false;
        if (!active) {
            WardenSettings.setMode(0);
            WardenSettings.setCoordinates(chest.getX()+" "+chest.getY()+" "+chest.getZ());
            WardenSettings.setMovementSmoothness(controls[0]);
            WardenSettings.setCameraSmoothness(controls[1]);
            before = corrections;
            last = p.position();
            delta = Vec3.ZERO;
            lastTick = System.nanoTime();
            WardenModule.start(mc);
            active = true;
            return false;
        }
        // In the last course the server returns the player only after the next
        // cell centre has been reached. The local waypoint can already be ahead.
        double threshold = kind() == 4 ? 2.39 : 1.78;
        if (kind()>=3 && WardenModule.state()==WardenModule.State.Moving
                && p.getX()<start.getX()-threshold && p.getX()>start.getX()-threshold-.42
                && Math.abs(p.getZ()-start.getZ()-.5)<.4) {
            // An integrated-server fixture returns the player to the same cell on
            // each attempted crossing. Never change client position, velocity or packets.
            server(mc, () -> {
                var sp = player(mc);
                sp.teleportTo(sp.level(),start.getX()-1.5,start.getY(),start.getZ()+.5,Set.of(),
                        sp.getYRot(),sp.getXRot(),false);
            });
        }
        long now = System.nanoTime();
        Vec3 step = p.position().subtract(last);
        if (WardenModule.state()==WardenModule.State.Moving) {
            if (p.horizontalCollision) collisions++;
            if (p.input.getMoveVector().y > .95 && p.zza < .90) reduced++;
            if (mc.options.keyJump.isDown()) jumps++;
            if (step.horizontalDistanceSqr()<.0001 && mc.options.keyUp.isDown()) stalled++;
            else stalled=0;
            longest=Math.max(longest,stalled);
            if (step.x*delta.x + step.z*delta.z < -.001) reversals++;
            System.out.printf(Locale.ROOT,"ROUTE_TICK %d %d %.1f %.4f %.4f %.4f %.2f %.2f %.2f %.2f %b %b %b %d%n",
                    index,ticks,(now-lastTick)*1e-6,step.x,step.y,step.z,p.getYRot(),p.getXRot(),
                    p.input.getMoveVector().y,p.zza,p.horizontalCollision,p.isSprinting(),p.onGround(),corrections-before);
        }
        last = p.position();
        delta = step;
        lastTick = now;
        if (WardenModule.isRunning() && WardenModule.lootedCount()==0 && ticks<280) return false;
        int count = WardenModule.lootedCount();
        System.out.printf("ROUTE_RESULT kind=%d sliders=%d/%d ticks=%d loot=%d collisions=%d stall=%d reduced=%d jumps=%d reversals=%d corrections=%d%n",
                kind(),controls[0],controls[1],ticks,count,collisions,longest,reduced,jumps,reversals,corrections-before);
        WardenModule.stop(mc);
        check(!mc.options.keyUp.isDown() && !mc.options.keyJump.isDown(),"Keys still held");
        if (!Boolean.getBoolean("dash.observeBaseline")) {
            check(count==1 && ticks<280, "Failed to reach original chest");
            check(longest<20 && reduced==0, "Stationary or attenuated input");
            if (kind()>=3) check(corrections-before>=2 && corrections-before<=8 && ticks<140,
                    "Did not recover promptly from corrections");
            else check(corrections==before && reversals==0 && collisions==0, "Unexpected rollback or collision");
        }
        active=false;
        ticks=collisions=stalled=longest=reduced=jumps=reversals=0;
        return ++index == SETTINGS.length*5;
    }
}
