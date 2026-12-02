#version 330 core

in vec2 vUv;
out vec4 FragColor;
uniform sampler2D uCloudTexture;
uniform float uOpacity;

void main() {
    vec4 cloud = texture(uCloudTexture, vUv);
    vec3 radiance = cloud.rgb / max(cloud.a, 0.0001);
    vec3 displayColor = pow(1.0 - exp(-max(radiance, vec3(0.0))), vec3(1.0 / 2.2));
    FragColor = vec4(displayColor * cloud.a, cloud.a) * uOpacity;
}
