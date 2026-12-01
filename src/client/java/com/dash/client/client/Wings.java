package com.dash.client.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.fabricmc.fabric.api.client.rendering.v1.LivingEntityFeatureRendererRegistrationCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;

final class Wings {
    private Wings() {
    }

    static boolean isEnabled() {
        return CosmeticsSettings.wings();
    }

    static void toggle() {
        CosmeticsSettings.toggleWings();
    }

    static void register() {
        CosmeticsSettings.load();
        LivingEntityFeatureRendererRegistrationCallback.EVENT.register((type, renderer, helper, context) -> {
            if (renderer instanceof AvatarRenderer<?> avatar) {
                helper.register(new WingLayer(avatar));
            }
        });
    }

    private static final class WingLayer extends RenderLayer<AvatarRenderState, PlayerModel> {
        private static final Identifier TEXTURE = Identifier.fromNamespaceAndPath(
                "dash-client", "textures/entity/wing_material.png");
        private static final Quad[] MESH = createMesh();

        private WingLayer(AvatarRenderer<?> renderer) {
            super(renderer);
        }

        @Override
        public void submit(PoseStack poses, SubmitNodeCollector collector, int light,
                           AvatarRenderState state, float yaw, float pitch) {
            if (!isEnabled() || SaveMode.isPaused()) {
                return;
            }
            var player = Minecraft.getInstance().player;
            if (player == null || state.id != player.getId() || state.isInvisible || state.isSpectator
                    || state.hasPose(Pose.SLEEPING) || state.chestEquipment.is(Items.ELYTRA)) {
                return;
            }

            float stride = Mth.clamp(state.walkAnimationSpeed * 2.2F, 0.0F, 1.0F);
            float breath = Mth.sin(state.ageInTicks * 0.125F);
            float step = Mth.sin(state.walkAnimationPos * 0.72F) * stride;
            float extension = Mth.clamp(stride + 0.35F * state.swimAmount, 0.0F, 1.0F);
            float sweep = -0.46F + extension * 0.24F + breath * 0.16F + step * 0.11F;
            float tilt = -0.07F + breath * 0.075F + step * 0.085F;
            float fold = -0.20F + extension * 0.18F - breath * 0.13F + step * 0.07F;
            float foldCos = Mth.cos(fold);
            float foldSin = Mth.sin(fold);
            float backpackOffset = state.chestEquipment.isEmpty() ? 0.185F : 0.221F;

            poses.pushPose();
            getParentModel().body.translateAndRotate(poses);
            for (int side : SIDES) {
                poses.pushPose();
                poses.translate(side * 0.168F, 0.230F, backpackOffset);
                if (side < 0) {
                    poses.scale(-1.0F, 1.0F, 1.0F);
                }
                poses.mulPose(Axis.YP.rotation(sweep));
                poses.mulPose(Axis.ZP.rotation(tilt));
                collector.submitCustomGeometry(poses, RenderTypes.entityCutoutNoCull(TEXTURE),
                        (pose, vertices) -> draw(pose, vertices, light, foldCos, foldSin));
                poses.popPose();
            }
            poses.popPose();
        }

        private static final int[] SIDES = {-1, 1};

        private static Quad[] createMesh() {
            Point shoulder = new Point(0.00F, 0.00F, 0.00F);
            Point crown = new Point(0.25F, -0.22F, 0.05F);
            Point knuckle = new Point(0.52F, -0.32F, 0.13F);
            Point upperTip = new Point(1.09F, -0.44F, 0.17F);
            Point outerCurve = new Point(0.90F, -0.23F, 0.21F);
            Point outerTip = new Point(1.04F, 0.10F, 0.26F);
            Point midCurve = new Point(0.70F, -0.02F, 0.20F);
            Point middleTip = new Point(0.76F, 0.39F, 0.33F);
            Point lowerCurve = new Point(0.43F, 0.18F, 0.15F);
            Point lowerTip = new Point(0.42F, 0.47F, 0.23F);
            Point innerCurve = new Point(0.24F, 0.28F, 0.10F);
            Point rootLower = new Point(0.06F, 0.36F, 0.038F);
            Point membraneCenter = new Point(0.38F, -0.20F, 0.13F);
            Point[] contour = {shoulder, crown, knuckle, upperTip, outerCurve, outerTip, midCurve,
                    middleTip, lowerCurve, lowerTip, innerCurve, rootLower};
            int[] panels = {0xFF40304F, 0xFF513760, 0xFF67416E, 0xFF442C57, 0xFF593861, 0xFF422B52,
                    0xFF664377, 0xFF4E345F, 0xFF614072, 0xFF473058, 0xFF583968, 0xFF392747};
            List<Quad> mesh = new ArrayList<>();
            Point rearCenter = membraneCenter.depth(0.009F);
            Point frontCenter = membraneCenter.depth(-0.009F);
            for (int i = 0; i < contour.length; i++) {
                Point a = contour[i];
                Point b = contour[(i + 1) % contour.length];
                Point rearA = a.depth(0.009F);
                Point rearB = b.depth(0.009F);
                Point frontA = a.depth(-0.009F);
                Point frontB = b.depth(-0.009F);
                triangle(mesh, rearCenter, rearA, rearB, panels[i]);
                triangle(mesh, frontCenter, frontB, frontA, panels[i]);
                quad(mesh, frontA, frontB, rearB, rearA, 0xFF8F698F);
            }

            rod(mesh, shoulder, crown, 0.041F, 0.036F, 0xFFB190C5, 0xFF433552);
            rod(mesh, crown, knuckle, 0.036F, 0.025F, 0xFFD2B1DD, 0xFF574067);
            rod(mesh, knuckle, upperTip, 0.027F, 0.002F, 0xFFDDBBE7, 0xFF5C4570);
            rod(mesh, knuckle, outerTip, 0.017F, 0.003F, 0xFFAD86BC, 0xFF674775);
            rod(mesh, knuckle, middleTip, 0.020F, 0.004F, 0xFFC194CB, 0xFF6B477E);
            rod(mesh, knuckle, lowerTip, 0.016F, 0.003F, 0xFFBC93CD, 0xFF5B3C6C);
            rod(mesh, shoulder, rootLower, 0.034F, 0.008F, 0xFF876AA0, 0xFF3A2B4C);
            rod(mesh, crown, membraneCenter, 0.018F, 0.006F, 0xFF956CAB, 0xFF4F3763);
            rod(mesh, membraneCenter, rootLower, 0.012F, 0.004F, 0xFF89649D, 0xFF4A335B);
            return mesh.toArray(Quad[]::new);
        }

        private static void rod(List<Quad> mesh, Point start, Point end, float startRadius, float endRadius,
                                int highlight, int shade) {
            float dx = end.x - start.x;
            float dy = end.y - start.y;
            float length = Mth.sqrt(dx * dx + dy * dy);
            float px = -dy / length;
            float py = dx / length;
            Point[] a = {
                    start.depth(startRadius), start.offset(px * startRadius, py * startRadius),
                    start.depth(-startRadius), start.offset(-px * startRadius, -py * startRadius)
            };
            Point[] b = {
                    end.depth(endRadius), end.offset(px * endRadius, py * endRadius),
                    end.depth(-endRadius), end.offset(-px * endRadius, -py * endRadius)
            };
            for (int i = 0; i < a.length; i++) {
                int next = (i + 1) % a.length;
                quad(mesh, a[i], b[i], b[next], a[next], i == 0 || i == 3 ? highlight : shade);
            }
            quad(mesh, a[3], a[2], a[1], a[0], shade);
            quad(mesh, b[0], b[1], b[2], b[3], highlight);
        }

        private static void triangle(List<Quad> mesh, Point a, Point b, Point c, int color) {
            quad(mesh, a, b, c, c, color);
        }

        private static void quad(List<Quad> mesh, Point a, Point b, Point c, Point d, int color) {
            float ux = b.x - a.x;
            float uy = b.y - a.y;
            float uz = b.z - a.z;
            float vx = c.x - a.x;
            float vy = c.y - a.y;
            float vz = c.z - a.z;
            float nx = uy * vz - uz * vy;
            float ny = uz * vx - ux * vz;
            float nz = ux * vy - uy * vx;
            float length = Mth.sqrt(nx * nx + ny * ny + nz * nz);
            if (length > 0.0F) {
                mesh.add(new Quad(a, b, c, d, color, nx / length, ny / length, nz / length));
            }
        }

        private static void draw(PoseStack.Pose pose, VertexConsumer vertices, int light, float cos, float sin) {
            for (Quad quad : MESH) {
                vertex(pose, vertices, quad.a, quad, light, cos, sin);
                vertex(pose, vertices, quad.b, quad, light, cos, sin);
                vertex(pose, vertices, quad.c, quad, light, cos, sin);
                vertex(pose, vertices, quad.d, quad, light, cos, sin);
            }
        }

        private static void vertex(PoseStack.Pose pose, VertexConsumer vertices, Point point, Quad quad,
                                   int light, float cos, float sin) {
            // The outer wing bends about the elbow; the inner membrane is attached to the player's back.
            float blend = Mth.clamp((point.x - 0.42F) / 0.58F, 0.0F, 1.0F);
            float x = point.x - 0.42F;
            float z = point.z - 0.13F;
            float bentX = point.x + blend * (x * cos + z * sin - x);
            float bentZ = point.z + blend * (z * cos - x * sin - z);
            float nx = quad.nx + blend * (quad.nx * cos + quad.nz * sin - quad.nx);
            float nz = quad.nz + blend * (quad.nz * cos - quad.nx * sin - quad.nz);
            vertices.addVertex(pose, bentX, point.y, bentZ)
                    .setColor(quad.color)
                    .setUv(0.5F, 0.5F)
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(light)
                    .setNormal(pose, nx, quad.ny, nz);
        }

        private record Point(float x, float y, float z) {
            private Point depth(float offset) {
                return new Point(x, y, z + offset);
            }

            private Point offset(float dx, float dy) {
                return new Point(x + dx, y + dy, z);
            }
        }

        private record Quad(Point a, Point b, Point c, Point d, int color, float nx, float ny, float nz) {
        }
    }
}
