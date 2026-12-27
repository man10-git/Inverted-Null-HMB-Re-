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
        vec3 acc = n_accent(vParams.r * 4.0);
        fragColor = vec4(acc * alpha * 0.9, 1.0);
        return;
    }
    // the body itself is a faint light source so it stays readable on the black floor
    fragColor = vec4(emit * 1.2 + base * 0.06, 1.0);
}
