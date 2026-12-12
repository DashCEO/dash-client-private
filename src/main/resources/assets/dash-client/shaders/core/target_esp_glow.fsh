#version 330

#moj_import <minecraft:dynamictransforms.glsl>

in vec2 shapeCoord;
in vec4 tint;

out vec4 fragColor;

void main() {
    bool ribbon = shapeCoord.y > 1.5;
    float distanceSquared = ribbon ? shapeCoord.x * shapeCoord.x : dot(shapeCoord, shapeCoord);
    if (distanceSquared > 1.0) discard;
    float core = exp(-distanceSquared * 6.0);
    float halo = exp(-distanceSquared * 2.2) * 0.55;
    float coverage = clamp(core + halo, 0.0, 1.0);
    vec4 color = tint * ColorModulator;
    fragColor = vec4(color.rgb, color.a * coverage);
}