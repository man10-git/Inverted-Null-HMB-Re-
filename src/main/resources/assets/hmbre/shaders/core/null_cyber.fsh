#version 150

#moj_import <hmbre:null_common.glsl>

// Inverted Null cyber space. Runs after opaque terrain, before entities. Reads a copy of the
// scene (color + depth) and replaces it - only the rendering, never the world data.
//
// Three layers: near  = perfectly flat grid floor around the arena origin
//               mid   = original terrain abstracted into black voxels with wireframe edges
//               far   = procedural background: monolith ring, floating fragments, tesseract
//
// Rays start at the real eye (EyeRel): the projection carries view bobbing (a translation), so
// assuming the eye at the camera origin makes the far floor slide back and forth while walking.

uniform sampler2D DiffuseSampler;
uniform sampler2D DepthSampler;
uniform sampler2D FinalDepthSampler;
uniform sampler2D PreDepthSampler;  // depth after the entity pass (water mode)
uniform float WaterMode;           // 1: only translucent surfaces in front of PreDepthSampler

uniform mat4 InvViewProj;
uniform mat4 ViewProj;
uniform vec3 EyeRel;         // eye relative to the camera position (view bobbing)
uniform vec3 OriginRel;      // arena origin (floor) relative to the camera
uniform float Time;          // seconds
uniform vec4 Progress;       // x crack radius (blocks), y distortion, z sky, w full
uniform vec3 Accent;
uniform vec3 Accent2;
uniform vec4 Params;         // x near radius, y far radius, z phase (0..4), w glow pass
uniform vec4 Impact0;        // xyz rel origin, w = kind * 2 + age (age 0..1, 0 = none)
uniform vec4 Impact1;
uniform vec4 Impact2;
uniform vec4 Impact3;
uniform vec4 Impact4;
uniform vec4 Impact5;
uniform vec4 Impact6;
uniform vec4 Impact7;
uniform vec4 Ring;           // xy center (x,z rel origin), z radius, w strength
uniform vec4 Field;          // xyz center rel origin, w radius
uniform vec4 GridA;          // xy corner (x,z rel origin), z cell size, w strength
uniform vec4 GridMask;       // danger cells, 4 x 24 bits
uniform vec4 GridMask2;      // collapsed cells, 4 x 24 bits
uniform vec4 Collapse;       // x collapse (dying) 0..1, y glitch burst 0..1
uniform vec4 Reveal;         // x reveal radius (>= 1e5: everything), y wave front strength
uniform vec4 NullPos;        // xyz Null rel origin, w local corruption strength
uniform vec4 Rain;           // x sky darkness, y data region, zw region center (x,z rel origin)
uniform mat4 OwRect;         // REALITY OVERWRITE: column i = (cx, cz, halfW, halfD)
uniform mat4 OwShift;        // column i = (shiftX, shiftZ, quarterTurns, 0)
uniform vec4 OwParams;       // x shift progress, y coordinate lines, z collapse, w active
// force attacks (see client/NullForceFx): pure presentation parameters
uniform vec4 ForceA;         // x desaturate, y erase radius (>= 1e5: none), z black void, w wireframe
uniform vec4 ForceB;         // x horizon flare, y horizon warp, z sky flip angle (rad), w folded ceiling height (0: none)
uniform vec4 ForceC;         // x invert, y rebuild radius around Null (0: none), zw unused

uniform vec2 Rainbow;        // x amount (debug Null), y hue (turns)

in vec2 texCoord;
out vec4 fragColor;

const float SKY_DEPTH = 0.99999;
const float PI = 3.14159265;

// ---- accents: per-pixel copies, so the rainbow can vary them over the space
vec3 uniformAccent() { return Accent; }
vec3 uniformAccent2() { return Accent2; }
vec3 gAccent = vec3(1.0);
vec3 gAccent2 = vec3(1.0);
#define Accent gAccent
#define Accent2 gAccent2

/** Muted rainbow, same curve as NullFx.hue. */
vec3 rainbow(float h) {
    return 0.03 + 0.55 * (0.5 + 0.5 * cos(6.2831853 * (h - vec3(0.0, 1.0, 2.0) / 3.0)));
}

/** Rings of hue that drift outwards over the floor and climb into the sky. */
void pickAccents(vec3 eye, vec3 dir) {
    gAccent = uniformAccent();
    gAccent2 = uniformAccent2();
    if (Rainbow.x <= 0.0) {
        return;
    }
    float r = 600.0;
    if (dir.y < -1e-4 && eye.y > 0.0) {
        r = min(r, length(eye.xz - dir.xz * (eye.y / dir.y)));
    }
    float h = Rainbow.y - 0.28 * log(1.0 + r / 12.0) - max(dir.y, 0.0) * 0.5;
    gAccent = mix(gAccent, rainbow(h), Rainbow.x);
    gAccent2 = mix(gAccent2, rainbow(h + 0.18), Rainbow.x);
}

// ---- energy wave (set once per pixel in main)
vec2 WD = vec2(1.0, 0.0);
float WF = 0.0;
float WH = 0.0;
float WON = 0.0;
float HG = 0.0;

vec3 posFromDepth(vec2 uv, float d) {
    vec4 p = InvViewProj * vec4(uv * 2.0 - 1.0, d * 2.0 - 1.0, 1.0);
    return p.xyz / p.w;
}

float depthFromPos(vec3 rel) {
    vec4 c = ViewProj * vec4(rel, 1.0);
    return clamp((c.z / c.w) * 0.5 + 0.5, 0.0, 1.0);
}

bool maskBit(vec4 m, int i) {
    int f = i / 24;
    int b = i - f * 24;
    float v = f == 0 ? m.x : (f == 1 ? m.y : (f == 2 ? m.z : m.w));
    return ((int(v + 0.5) >> b) & 1) == 1;
}

float second(vec3 g) {
    float mn = min(g.x, min(g.y, g.z));
    float mx = max(g.x, max(g.y, g.z));
    return g.x + g.y + g.z - mn - mx;
}

mat2 rot2(float a) {
    float c = cos(a);
    float s = sin(a);
    return mat2(c, s, -s, c);
}

float h1(float x) {
    return n_hash12(vec2(x, 17.31));
}

vec4 impactAt(int i) {
    return i == 0 ? Impact0 : (i == 1 ? Impact1 : (i == 2 ? Impact2 : (i == 3 ? Impact3 :
           (i == 4 ? Impact4 : (i == 5 ? Impact5 : (i == 6 ? Impact6 : Impact7))))));
}

/** Short random event: on for a fraction of the windows of length 1/rate. */
float glitchEvent(float id, float rate, float chance) {
    float ev = floor(Time * rate);
    return step(1.0 - chance, n_hash12(vec2(ev, id)));
}

float waveAt(vec3 p) {
    if (WON <= 0.0) {
        return 0.0;
    }
    float x = dot(p.xz, WD) - WF;
    float b = x < 0.0 ? exp(x * 0.035) : exp(-x * 0.25);
    float hgt = 1.0 - smoothstep(WH * 0.6, WH, p.y);
    return b * hgt * WON;
}

float easeOut(float x) {
    x = clamp(x, 0.0, 1.0);
    return 1.0 - (1.0 - x) * (1.0 - x) * (1.0 - x);
}

// ---------------------------------------------------------------- wire primitives

// Box wireframe hit by a ray. Returns edge intensity, the near hit point and its distance.
float boxWire(vec3 ro, vec3 rd, vec3 bmin, vec3 bmax, float widthScale, out float hitT, out vec3 hitP) {
    vec3 inv = 1.0 / rd;
    vec3 t0 = (bmin - ro) * inv;
    vec3 t1 = (bmax - ro) * inv;
    vec3 tmin = min(t0, t1);
    vec3 tmax = max(t0, t1);
    float tn = max(max(tmin.x, tmin.y), tmin.z);
    float tf = min(min(tmax.x, tmax.y), tmax.z);
    hitT = 1e9;
    hitP = vec3(0.0);
    if (tf < max(tn, 0.0)) {
        return 0.0;
    }
    float result = 0.0;
    for (int k = 0; k < 2; k++) {
        float t = k == 0 ? tn : tf;
        if (t <= 0.0) {
            continue;
        }
        vec3 p = ro + rd * t;
        vec3 dd = min(p - bmin, bmax - p);
        float w = t * 0.0016 * widthScale + 0.15;
        float e = 1.0 - smoothstep(w * 0.5, w, second(dd));
        result = max(result, e * (k == 0 ? 1.0 : 0.3));
        if (k == 0 || hitT > 1e8) {
            hitT = t;
            hitP = p;
        }
    }
    return result;
}

// Distance between a ray and a segment; t = ray distance of the closest point.
float segDist(vec3 ro, vec3 rd, vec3 a, vec3 b, out float t) {
    vec3 e = b - a;
    vec3 r = ro - a;
    float bb = dot(rd, e);
    float cc = dot(e, e);
    float dd = dot(rd, r);
    float ee = dot(e, r);
    float den = max(cc - bb * bb, 1e-5);
    float s = clamp((ee - bb * dd) / den, 0.0, 1.0);
    t = max(bb * s - dd, 0.0);
    return length(r + rd * t - e * s);
}

float lineI(float dist, float t, float width) {
    float w = t * 0.0014 * width + 0.08;
    return 1.0 - smoothstep(w * 0.5, w, dist);
}

// Rotating tesseract (4D cube projected to 3D).
float tesseract(vec3 ro, vec3 rd, vec3 c, float size, float time) {
    vec3 P[16];
    float a1 = time * 0.23;
    float a2 = time * 0.11;
    float a3 = time * 0.05;
    for (int i = 0; i < 16; i++) {
        vec4 v = vec4((i & 1) == 0 ? -1.0 : 1.0, (i & 2) == 0 ? -1.0 : 1.0,
                      (i & 4) == 0 ? -1.0 : 1.0, (i & 8) == 0 ? -1.0 : 1.0);
        v = vec4(v.x * cos(a1) - v.w * sin(a1), v.y, v.z, v.x * sin(a1) + v.w * cos(a1));
        v = vec4(v.x, v.y * cos(a2) - v.w * sin(a2), v.z, v.y * sin(a2) + v.w * cos(a2));
        float k = 2.8 / (2.8 - v.w * 0.85);
        vec3 q = v.xyz * k;
        q.xz = rot2(a3) * q.xz;
        q.xy = rot2(0.35) * q.xy;
        P[i] = c + q * size;
    }
    float best = 0.0;
    for (int i = 0; i < 16; i++) {
        for (int j = 0; j < 4; j++) {
            if (((i >> j) & 1) == 0) {
                float t;
                float d = segDist(ro, rd, P[i], P[i | (1 << j)], t);
                best = max(best, lineI(d, t, 1.4) * (j == 3 ? 0.75 : 1.0));
            }
        }
    }
    return best;
}

float octahedron(vec3 ro, vec3 rd, vec3 c, float size, mat3 R) {
    vec3 V[6];
    V[0] = c + R * vec3(size, 0.0, 0.0);
    V[1] = c + R * vec3(-size, 0.0, 0.0);
    V[2] = c + R * vec3(0.0, size, 0.0);
    V[3] = c + R * vec3(0.0, -size, 0.0);
    V[4] = c + R * vec3(0.0, 0.0, size);
    V[5] = c + R * vec3(0.0, 0.0, -size);
    float best = 0.0;
    for (int i = 0; i < 6; i++) {
        for (int j = i + 1; j < 6; j++) {
            if (j == i + 1 && (i & 1) == 0) {
                continue; // opposite vertices
            }
            float t;
            float d = segDist(ro, rd, V[i], V[j], t);
            best = max(best, lineI(d, t, 1.0));
        }
    }
    return best;
}

float ringWire(vec3 ro, vec3 rd, vec3 c, vec3 n, float radius, float dashes) {
    float den = dot(rd, n);
    if (abs(den) < 1e-4) {
        return 0.0;
    }
    float t = dot(c - ro, n) / den;
    if (t <= 0.0) {
        return 0.0;
    }
    vec3 p = ro + rd * t - c;
    float r = length(p);
    float w = t * 0.0012 + 0.1;
    float ring = 1.0 - smoothstep(w * 0.5, w, abs(r - radius));
    if (dashes > 0.0) {
        vec3 u = normalize(cross(n, abs(n.y) > 0.9 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0)));
        vec3 v = cross(n, u);
        float a = atan(dot(p, v), dot(p, u));
        ring *= step(0.35, fract(a / (2.0 * PI) * dashes + Time * 0.05));
    }
    return ring;
}

mat3 rotAxis(vec3 axis, float a) {
    axis = normalize(axis);
    float s = sin(a);
    float c = cos(a);
    float oc = 1.0 - c;
    return mat3(oc * axis.x * axis.x + c, oc * axis.x * axis.y + axis.z * s, oc * axis.z * axis.x - axis.y * s,
                oc * axis.x * axis.y - axis.z * s, oc * axis.y * axis.y + c, oc * axis.y * axis.z + axis.x * s,
                oc * axis.z * axis.x + axis.y * s, oc * axis.y * axis.z - axis.x * s, oc * axis.z * axis.z + c);
}

// Oriented box wire: rotates the ray into the box frame.
float obbWire(vec3 ro, vec3 rd, vec3 c, vec3 hsz, mat3 R, float widthScale) {
    mat3 Rt = transpose(R);
    vec3 lro = Rt * (ro - c);
    vec3 lrd = Rt * rd;
    float t;
    vec3 p;
    return boxWire(lro, lrd, -hsz, hsz, widthScale, t, p);
}

// ---------------------------------------------------------------- background (far layer)

vec3 cyberSky(vec3 rd, vec3 ro, float phase, out vec3 emit) {
    float h = rd.y;
    float azi = atan(rd.z, rd.x);
    vec3 base = mix(vec3(0.010, 0.013, 0.022), vec3(0.0, 0.0, 0.004), clamp(abs(h) * 2.5, 0.0, 1.0));
    base = mix(base, vec3(0.03, 0.0, 0.015), clamp(phase - 3.0, 0.0, 1.0) * 0.6);

    // horizon: slow pulse + distant flickering lights
    float pulse = 0.8 + 0.2 * sin(Time * 0.9 + azi * 3.0) * sin(Time * 0.37 - azi * 5.0);
    emit = Accent * 0.22 * pulse * exp(-abs(h) * 55.0);
    emit += Accent * 0.05 * exp(-abs(h) * 8.0);
    {
        float cell = floor(azi * 90.0);
        float hl = n_hash12(vec2(cell, 4.0));
        float yy = 0.004 + hl * 0.05;
        float on = step(0.55, fract(Time * (0.2 + hl * 0.9) + hl * 9.0));
        float dotI = (1.0 - smoothstep(0.0012, 0.003, abs(h - yy))) *
                     (1.0 - smoothstep(0.1, 0.35, abs(fract(azi * 90.0) - 0.5))) * step(0.72, hl);
        emit += mix(Accent, vec3(1.0), 0.5) * dotI * on * 0.9;
    }
    // energy wave pre-glow on the horizon it comes from
    if (HG > 0.0) {
        float facing = 0.5 + 0.5 * dot(normalize(rd.xz + 1e-5), -WD);
        emit += mix(Accent, vec3(1.0), 0.3) * HG * exp(-abs(h) * 25.0) * facing * 1.4;
    }

    float wire = 0.0;
    float glitchWin = floor(Time * 3.0);

    // giant monoliths: almost fixed, the surfaces and inner sections move
    float ringRot = Time * 0.004;
    for (int i = 0; i < 11; i++) {
        float fi = float(i);
        if (glitchEvent(fi + 40.0, 3.0, 0.035) > 0.5) {
            continue; // pillar vanishes for an instant
        }
        float a = fi * 0.5712 + n_hash12(vec2(fi, 3.1)) * 0.35 + ringRot;
        float r = 300.0 + n_hash12(vec2(fi, 7.7)) * 260.0;
        float w = 22.0 + n_hash12(vec2(fi, 1.3)) * 46.0;
        float top = 160.0 + n_hash12(vec2(fi, 9.4)) * 420.0;
        vec3 c = vec3(cos(a) * r, 0.0, sin(a) * r);
        vec3 bmin = c - vec3(w, 90.0, w);
        vec3 bmax = c + vec3(w, top, w);
        float t;
        vec3 p;
        float e = boxWire(ro, rd, bmin, bmax, 1.0, t, p);
        if (t < 1e8) {
            vec3 dd = min(p - bmin, bmax - p);
            float lw = t * 0.0016 + 0.15;
            float yLoc = p.y - bmin.y;
            // sections: blocks of 48 that occasionally slide up/down
            float sec = floor(yLoc / 48.0);
            float slide = (floor(n_hash12(vec2(sec + fi * 13.0, floor(Time * 0.35 + fi))) * 5.0) - 2.0) * 6.0;
            // horizontal lines scrolling upward
            float fy = (yLoc + slide) / 16.0 - Time * 0.12;
            float floors = 1.0 - smoothstep(lw * 0.3, lw * 0.7, abs(fract(fy + 0.5) - 0.5) * 16.0);
            float secLine = 1.0 - smoothstep(lw * 0.4, lw, abs(fract(yLoc / 48.0 + 0.5) - 0.5) * 48.0);
            // vertical ribs
            float horiz = abs(dd.x) < abs(dd.z) ? p.z : p.x;
            float ribs = 1.0 - smoothstep(lw * 0.3, lw * 0.7, abs(fract(horiz / 12.0 + 0.5) - 0.5) * 12.0);
            float flick = n_hash12(vec2(floor(horiz / 12.0 + 0.5) + fi * 7.0, floor(Time * 2.0)));
            ribs *= step(0.35, flick);
            // light scanline sweeping up the surface
            float scanY = mod(Time * 38.0 + n_hash12(vec2(fi, 5.5)) * 900.0, top + 120.0) - 90.0;
            float scan = exp(-abs(p.y - scanY) * 0.12);
            float flash = waveAt(p) * 1.6;
            float surf = floors * 0.32 + ribs * 0.18 + secLine * 0.5 + scan * 0.55;
            surf *= 0.55 + 0.45 * step(0.12, n_hash12(vec2(fi, floor(Time * 0.5))));
            e = max(e, surf * (1.0 + flash)) + flash * 0.25;
        }
        wire = max(wire, e);
    }

    // floating fragments of various sizes: rotate, bob, orbit, split and rejoin
    for (int i = 0; i < 9; i++) {
        float fi = float(i);
        float hs = n_hash12(vec2(fi, 4.2));
        float a = fi * 0.698 + 0.4 + Time * (0.004 + hs * 0.006) * (mod(fi, 2.0) < 0.5 ? 1.0 : -1.0);
        float r = 120.0 + fi * 38.0;
        float s = 10.0 + hs * 52.0;
        vec3 c = vec3(cos(a) * r, 190.0 + n_hash12(vec2(fi, 8.8)) * 260.0, sin(a) * r);
        c.y += sin(Time * (0.15 + hs * 0.2) + fi) * (6.0 + hs * 10.0);
        // irregular glitch: shown at a wrong place for an instant
        if (glitchEvent(fi + 70.0, 4.0, 0.03) > 0.5) {
            c += (vec3(n_hash12(vec2(fi, glitchWin)), n_hash12(vec2(glitchWin, fi)), n_hash12(vec2(fi + 3.0, glitchWin))) - 0.5) * 60.0;
        }
        mat3 R = rotAxis(vec3(n_hash12(vec2(fi, 1.0)) - 0.5, 0.6, n_hash12(vec2(fi, 2.0)) - 0.5),
                         Time * (0.05 + hs * 0.25));
        vec3 hsz = i % 3 == 1 ? vec3(s, s * 0.12, s * 0.8) : vec3(s);
        float flash = 1.0 + waveAt(c) * 1.8;
        float fw = 0.0;
        if (i % 4 == 2) {
            // splits into two halves and rejoins
            float ph = fract(Time * 0.05 + hs);
            float split = smoothstep(0.55, 0.75, ph) * (1.0 - smoothstep(0.85, 1.0, ph));
            vec3 off = R * vec3(s * 0.5 + split * s * 0.9, 0.0, 0.0);
            vec3 hh = vec3(hsz.x * 0.5, hsz.y, hsz.z);
            fw = max(obbWire(ro, rd, c + off, hh, R, 1.2), obbWire(ro, rd, c - off, hh, R, 1.2));
        } else {
            fw = obbWire(ro, rd, c, hsz, R, 1.2);
        }
        // small satellites orbiting the big ones
        if (s > 34.0) {
            for (int k = 0; k < 3; k++) {
                float fk = float(k);
                float oa = Time * (0.25 + fk * 0.08) + fk * 2.1 + fi;
                vec3 oc = c + vec3(cos(oa), sin(oa * 0.7 + fk) * 0.35, sin(oa)) * (s * 1.9 + fk * 6.0);
                mat3 R2 = rotAxis(vec3(0.3, 1.0, fk - 1.0), Time * (0.6 + fk * 0.3));
                fw = max(fw, obbWire(ro, rd, oc, vec3(2.5 + fk * 1.5), R2, 0.8) * 0.85);
            }
        }
        wire = max(wire, fw * flash);
    }

    // tesseract + geometric companions
    vec3 tc = vec3(150.0, 270.0 + sin(Time * 0.21) * 12.0, -330.0);
    float tes = tesseract(ro, rd, tc, 44.0, Time);
    wire = max(wire, tes * (1.0 + waveAt(tc)));
    wire = max(wire, ringWire(ro, rd, tc, normalize(vec3(sin(Time * 0.07), 1.0, cos(Time * 0.05))), 130.0, 24.0) * 0.7);
    wire = max(wire, ringWire(ro, rd, tc, normalize(vec3(1.0, 0.2, sin(Time * 0.09))), 160.0, 0.0) * 0.45);
    vec3 oc1 = vec3(-320.0, 330.0 + sin(Time * 0.17) * 18.0, 120.0);
    wire = max(wire, octahedron(ro, rd, oc1, 46.0, rotAxis(vec3(0.2, 1.0, 0.4), Time * 0.12)));
    vec3 oc2 = vec3(-60.0, 420.0 + sin(Time * 0.23 + 1.0) * 10.0, 380.0);
    wire = max(wire, octahedron(ro, rd, oc2, 30.0, rotAxis(vec3(1.0, 0.3, 0.1), -Time * 0.18)) * 0.9);
    wire = max(wire, ringWire(ro, rd, oc1, normalize(vec3(0.3, 1.0, 0.1)), 78.0, 12.0) * 0.6);

    emit += Accent * wire * 0.85;

    // ceiling lattice / abyss lattice
    if (rd.y > 0.0) {
        float t = (420.0 - ro.y) / rd.y;
        vec3 p = ro + rd * t;
        float g = n_grid(p.xz / 48.0, 1.0);
        emit += Accent * g * 0.10 * exp(-t * 0.0012);
    } else {
        float t = (-140.0 - ro.y) / rd.y;
        vec3 p = ro + rd * t;
        float g = n_grid(p.xz / 24.0, 1.0);
        emit += Accent2 * g * 0.06 * exp(-t * 0.002);
    }

    // energy wave as a light curtain crossing the space
    if (WON > 0.0) {
        vec3 far = ro + rd * 650.0;
        emit += mix(Accent, vec3(1.0), 0.25) * waveAt(far) * 0.35;
    }

    // DATA RAIN: the sky darkens and becomes a field of falling 0 / 1
    if (Rain.x > 0.0) {
        base *= 1.0 - 0.85 * Rain.x;
        emit *= 1.0 - 0.7 * Rain.x;
        float col = floor(azi * 46.0);
        float spd = 1.2 + n_hash12(vec2(col, 2.0)) * 2.4;
        float yy = h * 34.0 + Time * spd * 3.0;
        vec2 cell = vec2(col, floor(yy));
        vec2 lp = vec2(fract(azi * 46.0), fract(yy));
        float hc = n_hash12(cell);
        float trail = fract(-floor(yy) * 0.045 + Time * spd * 0.12 + n_hash12(vec2(col, 9.0)));
        float lum = pow(trail, 6.0);
        float glyph;
        if (hc > 0.5) {
            glyph = step(abs(lp.x - 0.5), 0.09) * step(abs(lp.y - 0.5), 0.34);
        } else {
            vec2 q = abs(lp - 0.5);
            glyph = step(max(q.x / 0.26, q.y / 0.36), 1.0) * (1.0 - step(max(q.x / 0.12, q.y / 0.24), 1.0));
        }
        emit += mix(Accent, vec3(1.0), lum * 0.5) * glyph * lum * Rain.x * step(-0.05, h) * 1.3;
    }
    // ...and a giant data region spreads overhead
    if (Rain.y > 0.0 && rd.y > 0.0) {
        float t = (34.0 - ro.y) / rd.y;
        vec3 p = ro + rd * t;
        vec2 lp = p.xz - Rain.zw;
        float R = 48.0 * Rain.y;
        float inside = 1.0 - smoothstep(R * 0.85, R, length(lp));
        float g = n_grid(lp / 2.0, 1.0) * 0.4 + n_grid(lp / 8.0, 1.5) * 0.8;
        vec2 bc = floor(lp / 2.0);
        float panel = step(0.86, n_hash12(bc + floor(Time * 6.0)));
        float edge = 1.0 - smoothstep(0.0, 1.5, abs(length(lp) - R));
        emit += (Accent * (g + panel * 0.5) * inside + vec3(1.0) * edge) * Rain.y;
        base *= 1.0 - 0.5 * inside * Rain.y;
    }

    // REALITY OVERWRITE: coordinate lines through the whole space
    if (OwParams.y > 0.0) {
        vec2 sc = vec2(azi / (2.0 * PI) * 96.0, h * 48.0);
        emit += Accent2 * n_grid(sc, 0.8) * 0.35 * OwParams.y;
    }

    // phase >= 3: corrupted scanlines in the void
    float corrupt = clamp(phase - 2.5, 0.0, 1.5);
    if (corrupt > 0.0) {
        float band = floor(rd.y * 260.0);
        float hsh = n_hash12(vec2(band, floor(Time * 7.0)));
        if (hsh > 1.0 - 0.012 * corrupt) {
            emit += mix(Accent2, Accent, 0.5) * 0.6;
        }
    }
    return base;
}

// ---------------------------------------------------------------- floor (near layer)

float lineMask(float x, float w) {
    float fw = max(fwidth(x), 1e-5);
    return 1.0 - clamp(abs(fract(x - 0.5) - 0.5) / fw / w, 0.0, 1.0);
}

vec3 floorLayer(vec3 hq, float t, float phase, vec2 camXZ, out vec3 emit) {
    vec2 p = hq.xz;
    float dist = length(p);
    vec3 base = vec3(0.004, 0.005, 0.008);
    emit = vec3(0.0);
    float tq = floor(Time * 20.0);

    // around Null: the space itself is broken
    float nk = 0.0;
    if (NullPos.w > 0.0) {
        float dn = length(p - NullPos.xz);
        nk = (1.0 - smoothstep(1.0, 3.6, dn)) * NullPos.w;
        if (nk > 0.0) {
            vec2 bc = floor(p * 2.0);
            float hb = n_hash12(bc + tq * 0.71);
            if (hb < 0.45 * nk) {
                p += (n_hash22(bc + tq) - 0.5) * 1.6 * nk;
            }
            float band = floor(p.y * 4.0);
            if (n_hash12(vec2(band, tq)) < 0.25 * nk) {
                p.x += (n_hash12(vec2(tq, band)) - 0.5) * 2.0;
            }
        }
    }

    // impacts on the ground: displace the grid radially / digital ripples (rain)
    float voidMask = 0.0;
    float shard = 0.0;
    float shock = 0.0;
    float ripple = 0.0;
    for (int i = 0; i < 8; i++) {
        vec4 im = impactAt(i);
        if (im.w <= 0.0 || im.y > 1.5) {
            continue;
        }
        float kind = floor(im.w * 0.5);
        float a = im.w - kind * 2.0;
        vec2 d = p - im.xz;
        if (kind > 1.5) {
            // DATA RAIN: square, quantised ripples
            float cheb = max(abs(d.x), abs(d.y));
            float dq = floor(cheb * 2.0) / 2.0;
            float R = 9.0 * easeOut(a);
            for (int k = 0; k < 3; k++) {
                float rr = R - float(k) * 1.5;
                if (rr > 0.0) {
                    ripple = max(ripple, (1.0 - smoothstep(0.0, 0.6, abs(dq - rr))) * (1.0 - a) * (1.0 - float(k) * 0.3));
                }
            }
            if (cheb < 1.2 * (1.0 - a)) {
                ripple = max(ripple, step(0.5, n_hash12(floor(p * 4.0) + tq)) * (1.0 - a));
            }
            continue;
        }
        float r = length(d);
        float size = kind > 0.5 ? 0.55 : 1.0;
        float R = 7.0 * size * easeOut(a * 2.5);
        float bend = exp(-abs(r - R) * 0.8) * (1.0 - a) * 0.9;
        p += normalize(d + 1e-4) * bend;
        shock = max(shock, (1.0 - smoothstep(0.0, 0.5, abs(r - R))) * (1.0 - a));
        if (r < R) {
            vec3 v = n_voronoi(d * 0.9 + im.xz);
            float edge = 1.0 - smoothstep(0.02, 0.07, v.x);
            float lift = n_hash12(v.yz);
            shard = max(shard, edge * (1.0 - a) * (0.4 + lift));
            if (lift < 0.45 * (1.0 - a) && r < R * 0.85) {
                voidMask = 1.0;
            }
        }
        if (r < 2.2 * size * (1.0 - a * 1.6)) {
            voidMask = 1.0;
        }
    }

    // REALITY OVERWRITE: rectangular regions are cut out and re-placed elsewhere
    float owBorder = 0.0;
    float owHole = 0.0;
    float owCollapse = 0.0;
    if (OwParams.w > 0.0) {
        float prog = OwParams.x;
        bool moved = false;
        for (int i = 0; i < 4; i++) {
            vec4 rc = OwRect[i];
            vec4 sh = OwShift[i];
            vec2 dc = rc.xy + sh.xy * prog;
            float ang = sh.z * 1.5707963 * prog;
            vec2 loc = rot2(-ang) * (p - dc);
            vec2 q = abs(loc) - rc.zw;
            if (q.x < 0.0 && q.y < 0.0) {
                moved = true;
                owBorder = max(owBorder, 1.0 - smoothstep(0.0, 0.35, -max(q.x, q.y)));
                p = rc.xy + loc;
                if (OwParams.z > 0.0) {
                    float hb = n_hash12(floor(p * 2.0) + tq);
                    owCollapse = step(hb, OwParams.z * 1.2);
                }
                break;
            }
        }
        if (!moved && prog > 0.0) {
            for (int i = 0; i < 4; i++) {
                vec4 rc = OwRect[i];
                vec2 q = abs(p - rc.xy) - rc.zw;
                if (q.x < 0.0 && q.y < 0.0) {
                    owHole = prog;
                    owBorder = max(owBorder, (1.0 - smoothstep(0.0, 0.3, -max(q.x, q.y))) * 0.6);
                }
            }
        }
    }

    // dimensional grid: offset / mirrored sectors
    float gridLines = 0.0;
    float danger = 0.0;
    float collapsed = 0.0;
    if (GridA.w > 0.0) {
        vec2 g = (p - GridA.xy) / GridA.z;
        if (g.x >= 0.0 && g.y >= 0.0 && g.x < 9.0 && g.y < 9.0) {
            vec2 cid = floor(g);
            int idx = int(cid.y) * 9 + int(cid.x);
            gridLines = n_grid(g, 2.2) * GridA.w;
            if (maskBit(GridMask, idx)) {
                danger = 1.0;
                vec2 lp = fract(g);
                lp = vec2(1.0 - lp.y, lp.x);   // the sector is rotated: the space is being edited
                p = (cid + lp) * GridA.z + GridA.xy;
            }
            if (maskBit(GridMask2, idx)) {
                collapsed = 1.0;
            }
        }
    }

    // world corruption ring
    float ring = 0.0;
    float corrupted = 0.0;
    if (Ring.w > 0.0) {
        float rr = length(p - Ring.xy);
        ring = (1.0 - smoothstep(0.0, 0.9, abs(rr - Ring.z))) * Ring.w;
        if (rr < Ring.z) {
            corrupted = Ring.w * (0.6 + 0.4 * smoothstep(Ring.z - 6.0, Ring.z, rr));
            vec2 jc = floor(p * 1.5);
            float j = n_hash12(jc + floor(Time * 14.0));
            p.x += (j - 0.5) * 0.9 * corrupted;
        }
    }

    // irregular glitch: a strip of the floor slips sideways for an instant
    {
        float ev = floor(Time * 5.0);
        float band = floor(p.y / 5.0);
        float hs = n_hash12(vec2(band, ev));
        if (hs > 0.985) {
            p.x += (n_hash12(vec2(ev, band)) - 0.5) * 6.0;
            emit += Accent * 0.15;
        }
    }

    // static fissures
    vec3 v = n_voronoi(p / 11.0);
    float sel = step(0.42, n_hash12(v.yz));
    float bw = v.x * 11.0;
    float core = (1.0 - smoothstep(0.06, 0.12, bw)) * sel;
    float rim = (1.0 - smoothstep(0.12, 0.6, bw)) * sel;
    // grid slips along fissures
    p += vec2(0.0, (n_hash12(v.yz + 0.5) - 0.5) * 0.35) * sel;

    float fadeMinor = exp(-t * 0.035);
    float fadeMajor = exp(-t * 0.012);
    // brightness travels over the floor like a slow swell
    float swell = 0.75 + 0.5 * (0.5 + 0.5 * sin(dot(p, vec2(0.045, 0.03)) - Time * 1.1))
                       * (0.5 + 0.5 * sin(dist * 0.08 - Time * 0.6));
    float minor = n_grid(p, 1.0) * 0.16 * fadeMinor;
    float major = n_grid(p / 8.0, 1.4) * 0.55 * fadeMajor * swell;
    emit += Accent * (minor + major);
    emit += Accent * 0.06 * exp(-dist * 0.07);

    // light running along the major lines
    {
        vec2 P8 = p / 8.0;
        float lx = lineMask(P8.x, 1.6);
        float lz = lineMask(P8.y, 1.6);
        float kx = floor(P8.x + 0.5);
        float kz = floor(P8.y + 0.5);
        float hx = h1(kx);
        float hz = h1(kz + 50.0);
        float ux = fract(P8.y * 0.09 * (hx > 0.5 ? 1.0 : -1.0) - Time * (0.12 + hx * 0.25) + hx * 7.0);
        float uz = fract(P8.x * 0.09 * (hz > 0.5 ? 1.0 : -1.0) - Time * (0.12 + hz * 0.25) + hz * 7.0);
        float px = smoothstep(0.86, 0.995, ux) * (1.0 - smoothstep(0.995, 1.0, ux)) * step(0.35, h1(kx + 9.0));
        float pz = smoothstep(0.86, 0.995, uz) * (1.0 - smoothstep(0.995, 1.0, uz)) * step(0.35, h1(kz + 19.0));
        emit += mix(Accent, vec3(1.0), 0.35) * (lx * px + lz * pz) * 1.3 * fadeMajor;
        // minor lines: short sparks
        vec2 P1 = p;
        float mk = floor(P1.x + 0.5);
        float mh = h1(mk + 300.0);
        if (mh > 0.86) {
            float um = fract(P1.y * 0.05 - Time * (0.4 + mh) + mh * 11.0);
            emit += Accent * lineMask(P1.x, 1.0) * smoothstep(0.9, 1.0, um) * 0.8 * fadeMinor;
        }
    }

    // data waves rolling from the distance toward the player
    {
        float dc = length(p - camXZ);
        float u = fract(dc / 70.0 + Time * 0.22);
        float front = smoothstep(0.93, 1.0, u) * (1.0 - smoothstep(0.995, 1.0, u));
        float bits = step(0.45, n_hash12(floor(p * 1.0) + floor(Time * 8.0)));
        emit += Accent * front * (0.25 + 0.5 * bits) * smoothstep(4.0, 12.0, dc) * fadeMajor;
    }

    // circular scan waves from the arena centre
    {
        float period = 6.0;
        float sr = mod(Time, period) / period * 160.0;
        float scan = exp(-abs(dist - sr) * 0.6) * (1.0 - sr / 160.0);
        emit += mix(Accent, vec3(1.0), 0.4) * scan * 0.6;
    }

    // energy wave crossing the space
    emit += mix(Accent, vec3(1.0), 0.3) * waveAt(vec3(p.x, 0.0, p.y)) * (0.2 + major * 2.0 + minor * 2.0);

    // a few tiles flicker - only parts of the space move
    vec2 cell = floor(p);
    float hc = n_hash12(cell + 17.0);
    if (hc > 0.988) {
        float on = step(0.55, fract(Time * (0.3 + hc) + hc * 13.0));
        emit += Accent * 0.10 * on * fadeMinor;
    }

    // fissure: black gap revealing a deeper layer
    if (core > 0.0) {
        float deep = n_grid(p * 2.0 + vec2(7.3, 1.1), 1.0) * 0.4;
        emit = mix(emit, Accent2 * deep * 0.5, core);
        base *= 1.0 - core;
    }
    emit += Accent * rim * 0.45 * (1.0 - core);

    // phase 3+: data rot (black blocks / red-purple noise)
    float rot = clamp(phase - 2.6, 0.0, 1.4);
    if (rot > 0.0) {
        vec2 bc = floor(p * 0.5);
        float hb = n_hash12(bc + floor(Time * 3.0) * 0.17);
        if (hb > 1.0 - 0.05 * rot) {
            emit = Accent2 * 0.35;
        } else if (hb < 0.035 * rot) {
            emit *= 0.1;
        }
    }

    // attack overlays
    emit += Accent * shard * 1.2 + vec3(1.0) * shock * 1.4;
    emit += mix(Accent, vec3(1.0), 0.6) * ripple * 1.4;
    emit += mix(Accent, vec3(1.0), 0.5) * ring * 2.0;
    if (corrupted > 0.0) {
        vec2 nc = floor(p * 2.0);
        float nz = n_hash12(nc + floor(Time * 20.0));
        emit = mix(emit, Accent2 * nz * 0.9, corrupted * 0.6);
    }
    if (danger > 0.0) {
        float pulse = 0.5 + 0.5 * sin(Time * 18.0);
        float hatch = step(0.5, fract((p.x + p.y) * 0.6));
        emit += mix(Accent, vec3(1.0, 0.25, 0.4), 0.35) * (0.12 + 0.18 * pulse) * (0.6 + 0.4 * hatch) * GridA.w;
    }
    emit += vec3(1.0) * gridLines * 0.9;
    if (collapsed > 0.0) {
        float nz = n_hash12(floor(p * 3.0) + floor(Time * 25.0));
        emit = Accent2 * step(0.7, nz) * 0.8;
        base = vec3(0.0);
    }
    // overwrite: fine coordinate lines, the hole left behind, the moved border
    if (OwParams.y > 0.0) {
        emit += Accent2 * n_grid(hq.xz * 2.0, 0.8) * 0.22 * OwParams.y * fadeMinor;
    }
    if (owHole > 0.0) {
        emit = mix(emit, Accent2 * n_grid(hq.xz * 4.0, 0.8) * 0.25, owHole);
        base = mix(base, vec3(0.0), owHole);
    }
    emit += vec3(1.0) * owBorder * 1.6;
    if (owCollapse > 0.0) {
        emit = Accent2 * step(0.6, n_hash12(floor(p * 3.0) + tq * 1.3)) * 1.2;
        base = vec3(0.0);
    }
    // around Null: black squares and over-bright blocks
    if (nk > 0.0) {
        vec2 bc = floor(hq.xz * 3.0);
        float hb = n_hash12(bc + tq * 1.37);
        if (hb < 0.2 * nk) {
            emit = vec3(0.0);
            base = vec3(0.0);
        } else if (hb > 1.0 - 0.14 * nk) {
            emit = mix(Accent2, vec3(1.0), step(0.5, n_hash12(bc + tq))) * 1.2;
        }
        emit += Accent * n_grid(hq.xz * 3.0 + (n_hash22(vec2(tq, 1.0)) - 0.5) * 2.0, 1.0) * 0.4 * nk;
    }
    if (voidMask > 0.0) {
        emit = vec3(0.0);
        base = vec3(0.0);
    }
    return base;
}

// ---------------------------------------------------------------- mid layer

vec3 terrainLayer(vec3 q, vec2 uv, float d, float distH, out vec3 emit) {
    vec3 fw = max(fwidth(q), vec3(1e-4));
    vec3 di = abs(q - floor(q + 0.5)) / fw;
    float edge1 = 1.0 - smoothstep(0.6, 1.6, second(di));
    vec3 q4 = q / 4.0;
    vec3 di4 = abs(q4 - floor(q4 + 0.5)) / max(fwidth(q4), vec3(1e-4));
    float edge4 = 1.0 - smoothstep(0.6, 1.8, second(di4));

    // silhouette from depth discontinuities
    vec2 px = 1.0 / vec2(textureSize(DepthSampler, 0));
    float c = length(posFromDepth(uv, d) - EyeRel);
    float sil = 0.0;
    for (int i = 0; i < 4; i++) {
        vec2 o = i == 0 ? vec2(px.x, 0.0) : (i == 1 ? vec2(-px.x, 0.0) : (i == 2 ? vec2(0.0, px.y) : vec2(0.0, -px.y)));
        float dn = texture(DepthSampler, uv + o).r;
        float ln = dn >= SKY_DEPTH ? 1e6 : length(posFromDepth(uv + o, dn) - EyeRel);
        sil = max(sil, step(c * 0.04 + 0.3, ln - c));
    }
    float fade = exp(-max(distH - Params.x, 0.0) * 0.02);
    // scanline climbing the abstracted terrain
    float scan = exp(-abs(fract(q.y / 24.0 - Time * 0.15) - 0.5) * 60.0) * 0.4;
    emit = Accent * (edge1 * 0.22 + edge4 * 0.45 + sil * 0.8 + scan * edge1) * fade;
    emit += mix(Accent, vec3(1.0), 0.3) * waveAt(q) * (0.15 + edge4);
    return vec3(0.006, 0.007, 0.011);
}

// ---------------------------------------------------------------- partial stages on the real world

float mainFissures(vec2 p, float dist, float radius) {
    float a = atan(p.y, p.x);
    float best = 1e3;
    for (int k = 0; k < 7; k++) {
        float fk = float(k);
        float ang = fk * 0.8976 + n_hash12(vec2(fk, 2.0)) * 0.6;
        ang += (n_vnoise(vec2(dist * 0.12, fk * 3.7)) - 0.5) * 0.9;
        float da = abs(mod(a - ang + 3.14159, 6.28318) - 3.14159);
        best = min(best, da * dist);
    }
    float w = 0.22 * (1.0 - dist / max(radius, 0.01)) + 0.04;
    return (1.0 - smoothstep(w * 0.5, w, best)) * step(dist, radius);
}

// Sky lookup direction while the space is turned over (INVERTED HORIZON).
vec3 forceSkyDir(vec3 rd) {
    if (ForceB.z == 0.0) {
        return rd;
    }
    float c = cos(ForceB.z);
    float s = sin(ForceB.z);
    return vec3(rd.x, rd.y * c - rd.z * s, rd.y * s + rd.z * c);
}

void main() {
    vec2 uv = texCoord;
    float nearR = Params.x;
    float farR = Params.y;
    float phase = Params.z;
    bool glowPass = Params.w > 0.5;

    // energy wave timeline: every 13 s a wave crosses the whole space
    {
        float period = 13.0;
        float cyc = floor(Time / period);
        float loc = Time - cyc * period;
        float ang = n_hash12(vec2(cyc, 3.3)) * 6.2831;
        WD = vec2(cos(ang), sin(ang));
        float run = clamp((loc - 1.5) / 7.0, 0.0, 1.0);
        WF = mix(-700.0, 700.0, run);
        WH = 25.0 + 650.0 * clamp((loc - 1.5) / 4.0, 0.0, 1.0);
        WON = smoothstep(1.3, 1.8, loc) * (1.0 - smoothstep(8.2, 8.6, loc)) * Progress.w;
        HG = smoothstep(0.0, 1.2, loc) * (1.0 - smoothstep(1.6, 3.2, loc)) * Progress.w;
    }

    vec3 ro = EyeRel;
    float d = texture(DepthSampler, uv).r;
    if (WaterMode > 0.5 && d >= texture(PreDepthSampler, uv).r - 1e-6) {
        discard;
    }
    bool sky = d >= SKY_DEPTH;
    vec3 rel = posFromDepth(uv, d);
    vec3 rd = normalize(posFromDepth(uv, 0.99) - ro);
    if (ForceB.y > 0.0) {
        // the boundary between ground and sky bends
        float az = atan(rd.z, rd.x);
        rd.y += ForceB.y * 0.12 * sin(az * 3.0 + Time * 1.7) * exp(-abs(rd.y) * 5.0);
        rd = normalize(rd);
    }
    pickAccents(ro - OriginRel, rd);
    vec3 q = rel - OriginRel;
    float distH = sky ? 1e6 : length(q.xz);
    float sceneT = sky ? 1e9 : length(rel - ro);

    // ---------------- mid-air bursts: the space itself bends and shatters where they explode
    vec3 airEmit = vec3(0.0);
    float airVoid = 0.0;
    float airT = 1e9;
    for (int i = 0; i < 8; i++) {
        vec4 im = impactAt(i);
        if (im.w <= 0.0 || im.y <= 1.5) {
            continue;
        }
        float kind = floor(im.w * 0.5);
        if (kind > 1.5) {
            continue;
        }
        float a = im.w - kind * 2.0;
        vec3 C = im.xyz + OriginRel;
        float R = (kind > 0.5 ? 3.2 : 6.0) * easeOut(a * 2.2);
        float tc = dot(C - ro, rd);
        if (tc <= 0.0 || tc > sceneT + R) {
            continue;
        }
        vec3 cl = ro + rd * tc;
        vec3 off = cl - C;
        float b = length(off);
        if (b > R * 1.25 + 0.5) {
            continue;
        }
        float life = 1.0 - a;
        vec3 n = off / max(b, 1e-4);
        // lensing: everything seen through the burst is displaced outward
        rd = normalize(rd + n * life * 0.06 * (1.0 - smoothstep(0.0, R, b)));
        float shell = exp(-abs(b - R) * 2.2) * life;
        // shards: a voronoi shell in the view plane, pieces drift outward
        vec3 u = normalize(cross(rd, abs(rd.y) > 0.9 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0)));
        vec3 v = cross(u, rd);
        vec2 q2 = vec2(dot(off, u), dot(off, v)) * (1.0 / max(0.4 + a, 0.4));
        vec3 vr = n_voronoi(q2 * 1.1 + im.xz);
        float edge = (1.0 - smoothstep(0.02, 0.08, vr.x)) * step(b, R);
        float lift = n_hash12(vr.yz);
        airEmit += Accent * edge * life * (0.6 + lift) * 1.2 + vec3(1.0) * shell * 1.3;
        airEmit += Accent2 * n_grid(q2 * 2.0, 1.0) * step(b, R) * life * 0.4;
        if (b < R * 0.8 && lift < 0.42 * life) {
            airVoid = 1.0;
            airT = min(airT, tc);
        }
    }

    // ---------------- real world (stages 1..3)
    vec2 suv = uv;
    if (Progress.y > 0.0 && distH > 18.0) {
        vec2 bc = floor(uv * vec2(64.0, 36.0));
        float st = floor(Time * 9.0);
        if (n_hash12(bc * 0.37 + st) < 0.05 * Progress.y) {
            suv.x += (n_hash12(bc + st * 1.3) - 0.5) * 0.05 * Progress.y;
        }
    }
    vec3 real = texture(DiffuseSampler, suv).rgb;
    vec3 realEmit = vec3(0.0);

    if (!sky && Progress.x > 0.0) {
        vec3 n = normalize(cross(dFdx(rel), dFdy(rel)));
        vec2 pc = abs(n.y) > 0.6 ? q.xz : (abs(n.x) > abs(n.z) ? q.zy : q.xy);
        float radius = Progress.x;
        float jag = (n_vnoise(vec2(atan(q.z, q.x) * 4.0, 1.0)) - 0.5) * radius * 0.25;
        float r = radius + jag;
        float fis = mainFissures(q.xz, distH, r);
        float net = 0.0;
        if (distH < r) {
            vec3 vv = n_voronoi(pc * 0.33);
            float sel = step(0.5, n_vnoise(pc * 0.07 + 3.0));
            float bw = vv.x / 0.33;
            float w = 0.05 + 0.08 * (1.0 - distH / max(r, 0.01));
            net = (1.0 - smoothstep(w * 0.5, w, bw)) * sel;
        }
        float crack = max(fis, net);
        if (crack > 0.0) {
            // the inside is not dirt: it is the lower layer showing through
            vec3 below = q + rd * (3.5 / max(abs(rd.y), 0.25));
            float g = n_grid(below.xz, 1.2);
            real = mix(real, vec3(0.0), crack);
            realEmit += (Accent * g * 0.9 + Accent2 * 0.05) * crack;
        }
        // glowing rims
        float rim = 0.0;
        if (distH < r + 1.0) {
            vec3 vv = n_voronoi(pc * 0.33);
            float sel = step(0.5, n_vnoise(pc * 0.07 + 3.0));
            rim = (1.0 - smoothstep(0.0, 0.25, vv.x / 0.33)) * sel * step(distH, r) * (1.0 - crack);
        }
        realEmit += Accent * rim * 0.5;
    }

    // stage 2: distant space distortion / cracks in the air
    if (Progress.y > 0.0 && (sky || distH > 24.0)) {
        // anchored to the view direction (a dome over the world), never to the screen
        vec3 dd = normalize(rd);
        vec2 sp = dd.xz / (abs(dd.y) + 0.22) * 2.6;
        vec3 vv = n_voronoi(sp);
        // only the sky dome cracks: below the horizon nothing (no mirrored copy on the ground)
        float above = smoothstep(0.0, 0.06, dd.y) * (sky ? 1.0 : step(24.0, distH));
        float sel = step(0.62, n_hash12(vv.yz)) * above;
        float line = (1.0 - smoothstep(0.0, 0.012, vv.x)) * sel * Progress.y;
        real = mix(real, vec3(0.0), line * 0.9);
        realEmit += Accent * (1.0 - smoothstep(0.0, 0.03, vv.x)) * sel * Progress.y * 0.45;
        // chromatic smear on far geometry
        real.r = mix(real.r, texture(DiffuseSampler, suv + vec2(0.003, 0.0) * Progress.y).r, 0.6);
    }

    // stage 3: the sky disappears
    if (sky && Progress.z > 0.0) {
        vec3 skyEmit;
        vec3 bg = cyberSky(rd, ro - OriginRel, phase, skyEmit);
        float thr = n_hash12(floor(uv * vec2(48.0, 27.0)));
        float m = clamp((Progress.z * 1.4 - thr * 0.4) * 2.5, 0.0, 1.0);
        real = mix(real, bg, m);
        realEmit = mix(realEmit, skyEmit, m);
    }

    // ---------------- full cyber space (stage 4)
    vec3 cyBase = real;
    vec3 cyEmit = realEmit;
    float cyDepth = d;
    float cyDist = sky ? 400.0 : distH;
    if (Progress.w > 0.0) {
        float tPlane = rd.y < -1e-4 ? (OriginRel.y - ro.y) / rd.y : -1.0;
        float tTerrain = sky ? 1e9 : sceneT;
        bool keep = !sky && distH >= nearR && distH < farR;
        vec3 e;
        vec3 ros = ro - OriginRel;
        if (keep && (tPlane <= 0.0 || tTerrain < tPlane)) {
            cyBase = terrainLayer(q, uv, d, distH, e);
            if (nearR < 0.0) {
                // Null world: real blocks stay as they are, only outlined by the space
                cyBase = real;
                e = realEmit + e * 0.45;
            }
            cyDepth = d;
            cyDist = distH;
        } else if (tPlane > 0.0 && length((ro + rd * tPlane - OriginRel).xz) < farR * 1.6) {
            vec3 hitRel = ro + rd * tPlane;
            vec3 hq = hitRel - OriginRel;
            cyBase = floorLayer(hq, tPlane, phase, ros.xz, e);
            float fogF = smoothstep(farR * 0.9, farR * 1.6, length(hq.xz));
            if (fogF > 0.0) {
                vec3 skyE;
                vec3 skyB = cyberSky(forceSkyDir(rd), ros, phase, skyE);
                cyBase = mix(cyBase, skyB, fogF);
                e = mix(e, skyE, fogF);
            }
            cyDepth = depthFromPos(hitRel);
            cyDist = length(hq.xz);
        } else {
            cyBase = cyberSky(forceSkyDir(rd), ros, phase, e);
            cyDepth = 1.0;
            cyDist = 400.0;
            if (ForceB.w > 0.0 && rd.y > 1e-4) {
                // the floor grid folds over and comes down as a ceiling
                float tC = (OriginRel.y + ForceB.w - ro.y) / rd.y;
                vec3 cq = ro + rd * tC - OriginRel;
                float cd = length(cq.xz);
                if (tC > 0.0 && cd < farR * 1.6) {
                    vec3 ce;
                    vec3 cb = floorLayer(vec3(cq.x, 0.0, cq.z), tC, phase, ros.xz, ce);
                    float fc = 1.0 - smoothstep(farR * 0.9, farR * 1.6, cd);
                    cyBase = mix(cyBase, cb, fc);
                    e = mix(e, ce, fc);
                    cyDist = mix(cyDist, cd, fc);
                }
            }
        }
        // null field: the space is erased
        if (Field.w > 0.0 && cyDepth < 1.0) {
            vec3 hp = posFromDepth(uv, cyDepth) - OriginRel;
            float fd = length(hp - Field.xyz);
            if (fd < Field.w) {
                float edge = 1.0 - smoothstep(0.0, 0.8, Field.w - fd);
                float nz = n_hash12(floor(hp.xz * 4.0) + floor(Time * 30.0));
                e = mix(vec3(0.0), mix(Accent, vec3(1.0), nz) * step(0.55, nz) * 1.5, edge);
                cyBase = vec3(0.0);
            }
        }
        cyEmit = e;
        if (ForceA.y < 1e5) {
            // erased from the far side inwards: only a dissolving white edge is left
            float edgeE = ForceA.y - cyDist;
            if (edgeE < 0.0) {
                cyBase = vec3(0.0);
                cyEmit = vec3(0.0);
            } else {
                float nz = n_hash12(floor(uv * vec2(160.0, 90.0)) + floor(Time * 20.0));
                cyEmit += vec3(1.0) * exp(-edgeE * 0.5) * step(0.45, nz) * 1.2;
            }
        }
    }

    // stage-4 switch: in a sweep that travels with the shockwave, or block-wise (collapse)
    float full = Progress.w;
    float m;
    float front = 0.0;
    if (Reveal.x < 1e5) {
        float dd = min(sky ? 400.0 : distH, cyDist);
        float jag = (n_vnoise(vec2(atan(rel.z - OriginRel.z, rel.x - OriginRel.x) * 5.0, Time * 4.0)) - 0.5) * (2.0 + Reveal.x * 0.05);
        float R = Reveal.x + jag;
        m = step(dd, R) * step(0.001, full);
        front = exp(-abs(dd - R) * 0.35) * Reveal.y;
    } else {
        float thr = n_hash12(floor(uv * vec2(80.0, 45.0)) + 0.123);
        m = step(thr, full);
    }
    if (Collapse.x > 0.0) {
        float thr2 = n_hash12(floor(uv * vec2(40.0, 22.0)) + floor(Time * 6.0));
        m *= step(Collapse.x, thr2);
    }

    vec3 base = mix(real, cyBase, m);
    vec3 emit = mix(realEmit, cyEmit, m);
    float outDepth = m > 0.5 ? cyDepth : d;
    emit += (vec3(1.0) * 0.8 + Accent) * front * 1.3;

    // irregular glitches over the cyber space: scan noise bands and small black squares
    if (m > 0.5) {
        float ev = floor(Time * 3.0);
        if (n_hash12(vec2(ev, 1.7)) > 0.72) {
            float y0 = n_hash12(vec2(ev, 2.9));
            float bandH = 0.004 + n_hash12(vec2(ev, 5.1)) * 0.02;
            if (abs(uv.y - y0) < bandH) {
                float nz = n_hash12(floor(uv * vec2(320.0, 90.0)) + floor(Time * 40.0));
                emit = mix(emit, Accent * nz, 0.7);
            }
        }
        vec2 bc = floor(uv * vec2(64.0, 36.0));
        float hs = n_hash12(bc + floor(Time * 2.5) * 0.73);
        if (hs > 0.9975) {
            vec2 lp = fract(uv * vec2(64.0, 36.0));
            float border = step(min(min(lp.x, lp.y), min(1.0 - lp.x, 1.0 - lp.y)), 0.08);
            base = vec3(0.0);
            emit = Accent * border * 0.6;
        }
    }

    // mid-air burst overlay
    emit += airEmit;
    if (airVoid > 0.0) {
        base = vec3(0.0);
        emit = vec3(0.0);
        outDepth = min(outDepth, depthFromPos(ro + rd * airT));
    }

    // glitch burst (phase shift / impact): RGB block noise
    if (Collapse.y > 0.0 && outDepth < SKY_DEPTH) {
        vec3 wp = posFromDepth(uv, outDepth) - OriginRel;
        vec3 cell = floor(wp / 1.5);
        float hb = n_hash13(cell + floor(Time * 6.0) * 1.7);
        if (hb < 0.025 * Collapse.y && length(wp) < 60.0) {
            vec3 f = abs(fract(wp / 1.5) - 0.5);
            float mx = max(f.x, max(f.y, f.z));
            float mn = min(f.x, min(f.y, f.z));
            float edge = smoothstep(0.42, 0.5, f.x + f.y + f.z - mx - mn);
            base = hb < 0.01 * Collapse.y ? vec3(0.0) : vec3(1.0) - base;
            emit = mix(emit * 0.3, Accent2 * 1.2, edge);
        }
    }

    if (Rainbow.x > 0.0) {
        // white highlights take the hue too and everything stays dim
        float pk = max(emit.r, max(emit.g, emit.b));
        vec3 tint = Accent / max(max(Accent.r, max(Accent.g, Accent.b)), 1e-3);
        emit = mix(emit, mix(emit, tint * min(pk, 1.0), 0.65) * 0.75, Rainbow.x);
    }

    // ---------------- force attacks (presentation only)
    if (ForceA.w > 0.0 && outDepth < SKY_DEPTH) {
        // everything is shown as its wireframe for a moment
        vec3 wq = posFromDepth(uv, outDepth) - OriginRel;
        vec3 f = abs(fract(wq + 1e-3) - 0.5);
        vec3 ed = step(vec3(0.465), f);
        float wire = clamp(ed.x * ed.y + ed.y * ed.z + ed.x * ed.z, 0.0, 1.0);
        base = mix(base, vec3(0.0), ForceA.w);
        emit = mix(emit, mix(Accent, vec3(1.0), 0.6) * wire * 1.4 + emit * 0.3, ForceA.w);
    }
    if (ForceA.x > 0.0) {
        vec3 lum = vec3(0.299, 0.587, 0.114);
        base = mix(base, vec3(dot(base, lum)), ForceA.x);
        emit = mix(emit, vec3(dot(emit, lum)), ForceA.x);
    }
    if (ForceB.x > 0.0) {
        float far = outDepth >= SKY_DEPTH ? 1.0 : 0.25;
        emit += mix(Accent, vec3(1.0), 0.75) * ForceB.x * far
                * (exp(-abs(rd.y) * 18.0) * 2.2 + exp(-abs(rd.y) * 3.0) * 0.25);
    }
    float voidK = ForceA.z;
    if (ForceC.y > 0.0) {
        // rebuilt from Null outwards
        vec3 wp = outDepth < SKY_DEPTH ? posFromDepth(uv, outDepth) : ro + rd * 1000.0;
        float dn = length(wp - OriginRel - NullPos.xyz);
        float outside = step(ForceC.y, dn);
        voidK = max(voidK, outside);
        emit += vec3(1.0) * exp(-abs(dn - ForceC.y) * 0.35) * 1.3 * (1.0 - outside);
    }
    base *= 1.0 - voidK;
    emit *= 1.0 - voidK;
    if (ForceC.x > 0.0) {
        base = mix(base, vec3(1.0) - clamp(base + emit, 0.0, 1.0), ForceC.x);
        emit *= 1.0 - ForceC.x;
    }

    gl_FragDepth = min(outDepth, 1.0);
    if (glowPass) {
        float fd = texture(FinalDepthSampler, uv).r;
        float lf = fd >= SKY_DEPTH ? 1e9 : length(posFromDepth(uv, fd) - ro);
        float lc = outDepth >= SKY_DEPTH ? 1e9 : length(posFromDepth(uv, outDepth) - ro);
        float vis = lf < lc * 0.995 - 0.05 ? 0.0 : 1.0;
        fragColor = vec4(emit * vis, 1.0);
    } else if (WaterMode > 0.5) {
        // water keeps a trace of its own surface (waves) under the cyber shading
        vec3 real = texture(DiffuseSampler, uv).rgb;
        fragColor = vec4(mix(base + emit, real, 0.22) + emit * 0.25, 1.0);
    } else {
        fragColor = vec4(base + emit, 1.0);
    }
}
