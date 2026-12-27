#version 150

#moj_import <hmbre:null_common.glsl>

// Walls of the lower layer seen through the rift: black, blue-white grid, fading into depth.
uniform float GlowMode;
uniform float GameTime;

in vec4 vColor;
in vec2 vUv;

out vec4 fragColor;

void main() {
    float t = GameTime * 1200.0;
    float minor = n_grid(vUv * 2.0, 1.0) * 0.35;
    float major = n_grid(vUv * 0.5, 1.5) * 0.8;
    // a single slow scan line - only a part of the space moves
    float scan = 1.0 - smoothstep(0.0, 0.08, abs(fract(vUv.y * 0.125 - t * 0.12) - 0.5));
    float depthFade = vColor.a;
    vec3 emit = vColor.rgb * (minor + major + scan * 0.25) * depthFade;
    if (GlowMode > 0.5) {
        fragColor = vec4(emit, 1.0);
    } else {
        fragColor = vec4(emit + vec3(0.002, 0.003, 0.006), 1.0);
    }
}
