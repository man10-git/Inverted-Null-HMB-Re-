#version 150

// Procedural item halo. local in [-1, 1]; vertexColor.r selects the style
// (0 OVERRIDE, 0.5 FIREWALL, 0.8 NULL HALO, 1 NULL), vertexColor.a is the opacity.
// Shapes are not just outlined: their insides are filled with wireframe.

uniform float GameTime;

in vec4 vertexColor;
in vec2 local;

out vec4 fragColor;

const float PI = 3.14159265;

mat2 rot(float a) {
    float c = cos(a);
    float s = sin(a);
    return mat2(c, -s, s, c);
}

float hash(float n) {
    return fract(sin(n * 12.9898) * 43758.5453);
}

// star with n spikes: signed distance-like value (negative inside)
float star(vec2 p, float n, float rIn, float rOut) {
    float k = 2.0 * PI / n;
    float a = atan(p.y, p.x);
    float aa = mod(a + k * 0.5, k) - k * 0.5;
    float r = mix(rOut, rIn, abs(aa) / (k * 0.5));
    return length(p) - r;
}

float hexagon(vec2 p, float r) {
    const vec3 k = vec3(-0.866025404, 0.5, 0.577350269);
    p = abs(p);
    p -= 2.0 * min(dot(k.xy, p), 0.0) * k.xy;
    p -= vec2(clamp(p.x, -k.z * r, k.z * r), r);
    return length(p) * sign(p.y);
}

float box(vec2 p, float h) {
    vec2 d = abs(p) - vec2(h);
    return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0);
}

// anti-aliased line on a value
float wire(float v, float w) {
    float fw = max(fwidth(v), 1e-4);
    return 1.0 - smoothstep(w, w + fw * 1.2, abs(v));
}

float gridWire(vec2 p, float w) {
    vec2 g = abs(fract(p) - 0.5);
    vec2 fw = max(fwidth(p), vec2(1e-4));
    vec2 l = 1.0 - smoothstep(vec2(0.5 - w) - fw, vec2(0.5 - w), g);
    return max(l.x, l.y);
}

float hexGridWire(vec2 p, float w) {
    vec2 r = vec2(1.0, 1.7320508);
    vec2 a = mod(p, r) - r * 0.5;
    vec2 b = mod(p - r * 0.5, r) - r * 0.5;
    vec2 g = dot(a, a) < dot(b, b) ? a : b;
    vec2 q = abs(g);
    float d = 0.5 - max(dot(q, normalize(r)), q.x);
    return 1.0 - smoothstep(w, w + max(fwidth(d), 1e-4) * 1.2, d);
}

// triangular lattice (three line families)
float triWire(vec2 p, float w) {
    float l = 0.0;
    for (int i = 0; i < 3; i++) {
        vec2 q = rot(float(i) * PI / 3.0) * p;
        float v = abs(fract(q.y) - 0.5);
        l = max(l, 1.0 - smoothstep(0.5 - w - fwidth(q.y), 0.5 - w, v));
    }
    return l;
}

// one eight-pointed star: four long and four short spikes
float star8(vec2 q, float rIn, float longR, float shortR) {
    return min(star(q, 4.0, rIn, longR), star(rot(PI / 4.0) * q, 4.0, rIn, shortR));
}

// Null Halo item: the halo itself behind the item. A black ring held by two counter-rotating
// wire rings, its rim cut into segments like a dial, and a slow white sweep around it.
vec4 nullHaloRing(vec2 p, float t) {
    float k = smoothstep(0.2, 0.8, 0.5 + 0.5 * sin(t * 0.35));
    vec3 W = mix(vec3(1.0), vec3(0.32), k);
    float r = length(p);
    float a = atan(p.y, p.x);
    // the ring body (filled black)
    float body = abs(r - 0.66) - 0.13;
    vec3 col = vec3(0.0);
    float alpha = 0.0;
    if (body < 0.0) {
        alpha = 0.95;
    }
    // rim wires
    float wo = wire(r - 0.79, 0.010);
    float wi = wire(r - 0.53, 0.008);
    // segmented dial between the rims, rotating
    float seg = 24.0;
    float sa = mod(a + t * 0.08, 2.0 * PI / seg) - PI / seg;
    float tick = (1.0 - smoothstep(0.004, 0.012, abs(sa) * r)) * step(abs(r - 0.66), 0.09);
    // inner counter-rotating dashed ring
    float dash = step(0.5, fract((a - t * 0.15) * 8.0 / PI));
    float wd = wire(r - 0.66, 0.006) * dash;
    // sweep: a bright arc travelling around the ring
    float sw = mod(a - t * 0.6, 2.0 * PI);
    float sweep = exp(-sw * 2.2) * step(body, 0.0);
    float w = max(max(wo, wi), max(tick * 0.55, wd * 0.8));
    col = mix(col, W, clamp(w + sweep * 0.7, 0.0, 1.0));
    alpha = max(alpha, max(wo, wi));
    // four small diamonds on the ring (the halo's spikes), turning slowly
    for (int i = 0; i < 4; i++) {
        vec2 q = rot(float(i) * PI * 0.5 + t * 0.05) * p - vec2(0.0, 0.92);
        float d = abs(q.x) * 1.6 + abs(q.y) - 0.09;
        if (d < 0.0) {
            alpha = 0.95;
            col = vec3(0.0);
        }
        float wdia = wire(d, 0.008);
        col = mix(col, W, wdia);
        alpha = max(alpha, wdia);
    }
    // faint glow around the outer rim only
    alpha = max(alpha, exp(-max(r - 0.79, 0.0) * 28.0) * 0.2 * step(0.79, r));
    if (alpha > 0.0 && r > 0.8 && wo < 0.5 && col == vec3(0.0)) {
        col = W * 0.6;
    }
    return vec4(col, alpha);
}

void main() {
    vec2 p = local;
    float t = GameTime * 1200.0;
    float style = vertexColor.r;
    if (style > 0.7 && style < 0.9) {
        vec4 h = nullHaloRing(p, t);
        float al = h.a * vertexColor.a;
        if (al < 0.01) discard;
        fragColor = vec4(h.rgb, al);
        return;
    }

    // nearly black eight-pointed stars, drawn with only a few thin wires
    vec3 W;
    float spin;
    if (style < 0.25) {
        // 0.2: OVERRIDE switched to the thorough erase
        W = style < 0.1 ? vec3(0.17, 1.0, 0.42) : vec3(0.74, 0.2, 1.0);
        spin = 0.12;
    } else if (style < 0.7) {
        W = vec3(0.3, 1.0, 0.85);
        spin = -0.09;
    } else {
        // Null: the wire fades between white and dim grey (a gradient, never a hard flip)
        float k = smoothstep(0.2, 0.8, 0.5 + 0.5 * sin(t * 0.35));
        W = mix(vec3(1.0), vec3(0.28), k);
        spin = -0.15;
    }

    vec2 q = rot(t * spin) * p;
    float d = star8(q, 0.36, 1.0, 0.7);
    float d2 = star8(rot(-t * spin * 2.0 + PI / 8.0) * p, 0.24, 0.62, 0.44);

    vec3 col = vec3(0.0);
    float alpha = 0.0;
    if (d < 0.0) {
        col = vec3(0.0);
        alpha = 0.96;
    }
    // wires: the outline of the big star, the inner star, and the spokes to each tip
    float w1 = wire(d, 0.012);
    float w2 = wire(d2, 0.008) * step(d, 0.0);
    float a = atan(q.y, q.x);
    float k = PI / 4.0;
    float aa = mod(a + k * 0.5, k) - k * 0.5;
    float spoke = (1.0 - smoothstep(0.004, 0.012, abs(aa) * length(q))) * step(d, 0.0) * step(0.3, length(q));
    col = mix(col, W, max(w1, max(w2 * 0.7, spoke * 0.45)));
    alpha = max(alpha, w1);
    // the faintest glow around the outline only
    alpha = max(alpha, exp(-max(d, 0.0) * 30.0) * 0.18 * step(0.0, d));
    if (d >= 0.0 && w1 < 0.5) {
        col = W * 0.6;
    }
    alpha *= vertexColor.a;
    if (alpha < 0.01) discard;
    fragColor = vec4(col, alpha);
}
