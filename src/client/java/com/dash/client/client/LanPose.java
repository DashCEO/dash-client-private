package com.dash.client.client;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

/** A bounded sample of the current view. No chat, account IDs, NBT, packets or inventory contents. */
record LanPose(int serial, boolean visible, int dimension, double x, double y, double z,
               float yaw, float pitch, int stance, int health, int food, int slot, int item,
               long time, float rain, float thunder, List<Actor> actors) {
    static final int KIND = 41;
    private static final int MAX_ACTORS = 48;
    record Actor(int id, int type, float dx, float dy, float dz, float yaw, float pitch, int item) {}

    // Servers can name many worlds independently of their dimension type. The viewer has
    // only vanilla registries. Project onto one of its three known layouts, never a remote ID.
    record Layout(int dimension, int sourceMin, int viewMin, int sections) {
        static Layout forWorld(Level world, int playerSection) {
            var type = world.dimensionType();
            int dimension = switch (type.skybox()) {
                case END -> 2;
                case NONE -> type.hasCeiling() || !type.hasSkyLight() ? 1 : 0;
                case OVERWORLD -> 0;
            };
            return fit(dimension, world.getMinSectionY(), world.getSectionsCount(), playerSection);
        }

        static Layout fit(int dimension, int min, int count, int playerSection) {
            int base = dimension == 0 ? -4 : 0;
            int size = dimension == 0 ? 24 : 16;
            // Preserve actual Y wherever possible. Extra-tall worlds use a bounded window
            // shared by pose, terrain and lighting. This never changes the live player's Y.
            int start = count <= size ? Math.clamp(base, min + count - size, min)
                    : Math.clamp(playerSection - size / 2, min, min + count - size);
            return new Layout(dimension, start, base, size);
        }

        boolean covers(int min, int count, int playerSection) {
            return (sourceMin <= min || playerSection >= sourceMin + 3)
                    && (sourceMin + sections >= min + count || playerSection < sourceMin + sections - 3);
        }

        double displayY(double y) { return y + 16 * (viewMin - sourceMin); }
    }

    ResourceKey<Level> world() {
        return switch (dimension) {
            case 0 -> Level.OVERWORLD;
            case 1 -> Level.NETHER;
            case 2 -> Level.END;
            default -> throw new IllegalArgumentException();
        };
    }

    private static int visual(ItemStack stack) {
        return stack.isEmpty() || !BuiltInRegistries.ITEM.getKey(stack.getItem()).getNamespace().equals("minecraft")
                ? 0 : Item.getId(stack.getItem());
    }

    static ItemStack display(int id) {
        var item = BuiltInRegistries.ITEM.byId(id);
        return item == null || item == Items.AIR || !BuiltInRegistries.ITEM.getKey(item).getNamespace().equals("minecraft")
                ? ItemStack.EMPTY : new ItemStack(item);
    }

    static byte[] capture(Minecraft mc, int grantSerial, boolean visible, Layout layout) {
        var player = mc.player;
        var world = mc.level;
        ByteBuffer b = ByteBuffer.allocate(96 + MAX_ACTORS * 32);
        b.put((byte)KIND).putInt(visible ? grantSerial : 0).put((byte)(visible ? 1 : 0)).put((byte)layout.dimension());
        b.putDouble(player.getX()).putDouble(layout.displayY(player.getY())).putDouble(player.getZ());
        b.putFloat(Mth.wrapDegrees(player.getYRot())).putFloat(Mth.clamp(player.getXRot(), -90, 90));
        b.put((byte)(player.isCrouching() ? 1 : player.isSwimming() ? 2 : 0));
        b.put((byte)Math.clamp((int)Math.ceil(player.getHealth()), 0, 255)).put((byte)Math.clamp(player.getFoodData().getFoodLevel(), 0, 20))
            .put((byte)player.getInventory().getSelectedSlot()).putInt(visual(player.getMainHandItem()));
        b.putLong(world.getDayTime()).putFloat(weather(world.getRainLevel(1))).putFloat(weather(world.getThunderLevel(1)));
        int offset = b.position(), count = 0;
        b.put((byte)0);
        int rays = 0;
        if (visible) for (var e : world.entitiesForRendering()) {
            if (!(e instanceof LivingEntity actor) || actor == player || !actor.isAlive() || actor.isInvisible()
                    || !(actor.distanceToSqr(player) <= 48 * 48)
                    || !Float.isFinite(actor.getYHeadRot()) || !Float.isFinite(actor.getXRot())) continue;
            if (++rays > 96) break;
            if (!player.hasLineOfSight(actor)) continue;
            if (!BuiltInRegistries.ENTITY_TYPE.getKey(actor.getType()).getNamespace().equals("minecraft")) continue;
            int type = actor instanceof Player ? -1 : BuiltInRegistries.ENTITY_TYPE.getId(actor.getType());
            b.putInt(actor.getId()).putInt(type).putFloat((float)(actor.getX()-player.getX()))
                .putFloat((float)(actor.getY()-player.getY())).putFloat((float)(actor.getZ()-player.getZ()))
                .putFloat(Mth.wrapDegrees(actor.getYHeadRot())).putFloat(Mth.clamp(actor.getXRot(), -90, 90))
                .putInt(visual(actor.getMainHandItem()));
            if (++count == MAX_ACTORS) break;
        }
        b.put(offset, (byte)count);
        return Arrays.copyOf(b.array(), b.position());
    }

    private static float weather(float value) {
        return Float.isFinite(value) ? Mth.clamp(value, 0, 1) : 0;
    }

    private static float bounded(ByteBuffer b, float lo, float hi) throws IOException {
        float f = b.getFloat();
        if (!(lo <= f && f <= hi)) throw new IOException("Invalid pose");
        return f;
    }

    static LanPose decode(byte[] data) throws IOException {
        if (data == null || data.length < 63 || data.length > 63 + 32 * MAX_ACTORS) throw new IOException("Size");
        ByteBuffer b = ByteBuffer.wrap(data);
        if (b.get() != KIND) throw new IOException("Type");
        int serial = b.getInt(), visible = b.get(), dim = b.get();
        double x = b.getDouble(), y = b.getDouble(), z = b.getDouble();
        float yaw = bounded(b,-180,180), pitch = bounded(b,-90,90);
        int stance = b.get(), hp = Byte.toUnsignedInt(b.get()), food = b.get(), slot = b.get(), item = b.getInt();
        long time = b.getLong();
        float rain = bounded(b,0,1), thunder = bounded(b,0,1);
        int count = Byte.toUnsignedInt(b.get());
        if (serial < 0 || visible < 0 || visible > 1 || visible == 0 && (serial != 0 || count != 0)
                || dim < 0 || dim > 2 || !(Math.abs(x) <= 30_000_000 && Math.abs(z) <= 30_000_000 && Math.abs(y) <= 20_000_000)
                || stance < 0 || stance > 2 || slot < 0 || slot > 8 || item < 0 || food < 0 || food > 20
                || count > MAX_ACTORS || b.remaining() != count * 32) throw new IOException("Pose");
        var actors = new ArrayList<Actor>(count);
        for (int i=0; i<count; i++) {
            int id = b.getInt(), type = b.getInt();
            if (type < -1 || type >= BuiltInRegistries.ENTITY_TYPE.size()) throw new IOException("Actor");
            actors.add(new Actor(id, type, bounded(b,-49,49), bounded(b,-49,49), bounded(b,-49,49),
                    bounded(b,-180,180), bounded(b,-90,90), b.getInt()));
        }
        return new LanPose(serial,visible==1,dim,x,y,z,yaw,pitch,stance,hp,food,slot,item,time,rain,thunder,actors);
    }
}
