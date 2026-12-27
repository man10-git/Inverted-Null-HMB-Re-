#version 150

#moj_import <hmbre:null_common.glsl>
#moj_import <hmbre:null_body.glsl>

uniform sampler2D Sampler0;
uniform float GameTime;

in vec4 vParams;
in vec2 vUv;
in vec3 vNormal;

out vec4 fragColor;

void main() {
    vec4 tex = texture(Sampler0, vUv);
    if (tex.a < 0.1) {
        discard;
    }
    float t = GameTime * 1200.0;
    vec3 base;
    vec3 emit;
    if (!n_body(tex, vUv, vParams, normalize(vNormal), t, base, emit)) {
        discard;
    }
    emit = n_dominate(emit);
    base = mix(base, base * vec3(0.55, 1.0, 0.7), Dominance * 0.6);
    float alpha = vParams.a;
    if (alpha < 0.99) {
        // afterimage: flat accent silhouette with scanlines
        vec3 acc = n_accent(vParams.r * 4.0);
        float scan = 0.55 + 0.45 * step(0.5, fract(gl_FragCoord.y * 0.25));
        fragColor = vec4(acc * 0.8 + emit * 0.5, alpha * scan);
        return;
    }
    fragColor = vec4(base + emit, 1.0);
}
