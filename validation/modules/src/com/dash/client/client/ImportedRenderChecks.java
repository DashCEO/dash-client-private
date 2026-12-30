package com.dash.client.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/** Offline source-equivalence checks for the imported geometry, filters and countdown rules. */
public final class ImportedRenderChecks {
    private static int count;
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        count++;
    }

    public static void main(String[] args) {
        BlockPos lo = new BlockPos(-2070, -60, -2076);
        BlockPos hi = new BlockPos(-1921, -35, -1929);
        require(WardenESP.inRegion(lo) && WardenESP.inRegion(hi), "inclusive bounds");
        for (BlockPos outside : List.of(lo.west(), lo.north(), lo.below(), hi.east(), hi.south(), hi.above()))
            require(!WardenESP.inRegion(outside), "excluded " + outside);
        require(WardenESP.findNearestChest(List.of(lo, hi), lo.above(3)).equals(lo), "matching column");
        require(WardenESP.findNearestChest(List.of(lo, hi), lo.east()) == null, "wrong column");
        require(WardenESP.countdown("respawn 07:04") == 424000, "MM:SS");
        require(WardenESP.countdown("12:4") < 0, "malformed timer");
        require(WardenESP.anarchyNumber("Анархия- 201\nother") == 201, "tab header");
        require(WardenESP.anarchyNumber("Анархия-unknown") == -1, "malformed tab");
        var timer = new WardenESP.ChestTimer(lo, 60_000, 8);
        timer.updateTimer(63_000);
        require(timer.getRemainingTime() <= 60_000, "small differences ignored");
        timer.updateTimer(80_000);
        require(timer.getRemainingTime() > 75_000, "large differences resynchronized");

        var path = new PearlTracer.PearlPath();
        Vec3 origin = new Vec3(2, 80, 0);
        Vec3 velocity = new Vec3(1, .5, 0);
        PearlTracer.predict(path, origin, velocity, (motion, pos) -> pos.x >= 4.8);
        require(path.ticks == 3 && Math.abs(path.landing.x - 4.9701) < 1e-5, "drag, pre-collision anchor");
        require(path.list.size() == 2 && Math.abs(path.list.get(1).y - 80.965) < 1e-6, "gravity and stride");
        float t = PearlTracer.progress(0, origin.lerp(path.list.get(1), .25), path.list);
        require(Math.abs(t - .25) < 1e-5, "segment interpolation");
        require(PearlTracer.progress(t, origin, path.list) == t, "monotone progress");
        PearlTracer.predict(path, origin, velocity, (motion, pos) -> true);
        require(path.ticks == 0 && path.landing.equals(origin), "instant collision");
        require(path.timeLabel().equals("0.0c"), "zero label");
        PearlTracer.predict(path, new Vec3(0, 1000, 0), Vec3.ZERO, (motion, pos) -> false);
        require(path.ticks == 200 && path.list.size() == 100 && path.landing.equals(path.list.getLast()), "fallback");
        require(path.timeLabel().equals("10c"), "ten second label");

        var controls = new ArrayList<DashModuleSettings.Control>();
        SkyShader.controls(controls);
        require(controls.getFirst().options().equals(List.of("Fog", "Aurora", "Stars", "Plasma", "Neon")), "sky modes");
        require(SkyShader.opacity(false) == 1F && SkyShader.opacity(true) == .5F, "Iris blending");
        Properties props = new Properties();
        SkyShader.capture(props);
        require(props.size() == 11 && !RenderModuleFile.flag(props, "skyShader.manualOpacity"), "opacity override");
        controls.clear();
        PearlTracer.controls(controls);
        require(controls.stream().filter(c -> c.kind() == DashModuleSettings.Kind.TOGGLE && c.bool()).count() == 6,
                "pearl switches");
        require(controls.stream().filter(c -> c.kind() == DashModuleSettings.Kind.COLOR).count() == 4,
                "pearl path, landing and friend colors");
        props.clear();
        PearlTracer.capture(props);
        require(props.size() == 11 && props.getProperty("pearlTracer.scale").equals("0.3"), "pearl profile");
        System.out.println("PASS " + count + " imported render checks");
    }
}
