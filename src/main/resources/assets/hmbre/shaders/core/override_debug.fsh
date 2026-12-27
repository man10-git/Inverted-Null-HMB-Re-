#version 150

#moj_import <hmbre:null_common.glsl>

// OVERRIDE debug space. Same three-layer construction as the Null cyber space, but everything
// is regular: an exact coordinate grid with axes, abstracted terrain on a fixed lattice and a
// closed, ordered room as background. Black / green. The region is a cube, never a sphere.

uniform sampler2D DiffuseSampler;
uniform sampler2D DepthSampler;
uniform sampler2D FinalDepthSampler;
uniform sampler2D PreDepthSampler;  // depth after the entity pass (water mode)
uniform float WaterMode;
uniform float Lift;                // height of the user above the floor (floor = world bottom)

uniform mat4 InvViewProj;
uniform mat4 ViewProj;
uniform vec3 EyeRel;
uniform vec3 OriginRel;   // session floor (world bottom, below the user) relative to the camera
uniform float Time;
uniform vec4 Region;      // x cube half size, y front strength, z near (flat) radius, w glow pass
uniform vec4 Extra;       // x Null cyber space present (collision), y far radius, z deletion flash, w performance mode

in vec2 texCoord;
out vec4 fragColor;

const float SKY_DEPTH = 0.99999;
uniform float Full;               // the thorough erase: purple instead of green

vec3 tint(vec3 c) {
    return mix(c, vec3(c.g * 0.55 + c.b * 0.45, c.r, c.g), Full);
}

#define G tint(vec3(0.16, 1.0, 0.42))
const float ROOM = 200.0;
const float ROOM_TOP = 180.0;
const float TILE = 6.0;

vec3 posFromDepth(vec2 uv, float d) {
    vec4 p = InvViewProj * vec4(uv * 2.0 - 1.0, d * 2.0 - 1.0, 1.0);
    return p.xyz / p.w;
}

float depthFromPos(vec3 rel) {
    vec4 c = ViewProj * vec4(rel, 1.0);
    return clamp((c.z / c.w) * 0.5 + 0.5, 0.0, 1.0);
}

float line1(float x, float w) {
    float fw = max(fwidth(x), 1e-5);
    return (1.0 - clamp(abs(fract(x - 0.5) - 0.5) / fw / w, 0.0, 1.0)) * clamp(1.0 - fw * 2.5, 0.0, 1.0);
}

float second(vec3 g) {
    float mn = min(g.x, min(g.y, g.z));
    float mx = max(g.x, max(g.y, g.z));
    return g.x + g.y + g.z - mn - mx;
}

// ---- floor: exact coordinate grid
vec3 floorLayer(vec2 p, float t, out vec3 emit) {
    float fade = exp(-t * 0.006);
    float minor = n_grid(p, 1.0) * 0.12 * exp(-t * 0.03);
    float major = n_grid(p / 8.0, 1.3) * 0.45 * fade;
    float block = n_grid(p / 64.0, 2.0) * 0.6 * fade;
    // axes through the origin, with a tick every block and a longer one every 8
    float ax = (1.0 - clamp(abs(p.y) / max(fwidth(p.y), 1e-4) / 2.5, 0.0, 1.0));
    float az = (1.0 - clamp(abs(p.x) / max(fwidth(p.x), 1e-4) / 2.5, 0.0, 1.0));
    float tickX = line1(p.x, 1.0) * step(abs(p.y), mod(p.x, 8.0) < 0.5 ? 0.6 : 0.25);
    float tickZ = line1(p.y, 1.0) * step(abs(p.x), mod(p.y, 8.0) < 0.5 ? 0.6 : 0.25);
    emit = G * (minor + major + block) + mix(G, vec3(1.0), 0.4) * (ax + az) * 1.2 + G * (tickX + tickZ) * 0.9;
    // orderly scan: a straight line sweeps the floor along X, then along Z
    float ph = mod(Time, 8.0);
    float coord = ph < 4.0 ? p.x : p.y;
    float sweep = mod(ph, 4.0) / 4.0 * 240.0 - 120.0;
    emit += G * exp(-abs(coord - sweep) * 0.7) * 0.5 * fade;
    // measured cells: every 16 blocks a small cross marker
    vec2 c16 = abs(fract(p / 16.0 + 0.5) - 0.5) * 16.0;
    float cross = step(min(c16.x, c16.y), 0.06) * step(max(c16.x, c16.y), 0.7);
    emit += vec3(1.0) * cross * 0.6 * fade;
    return tint(vec3(0.0, 0.006, 0.002));
}

// ---- background: a closed, ordered room with rows of identical columns
float boxWire(vec3 ro, vec3 rd, vec3 bmin, vec3 bmax, out float hitT) {
    vec3 inv = 1.0 / rd;
    vec3 t0 = (bmin - ro) * inv;
    vec3 t1 = (bmax - ro) * inv;
    vec3 tmin = min(t0, t1);
    vec3 tmax = max(t0, t1);
    float tn = max(max(tmin.x, tmin.y), tmin.z);
    float tf = min(min(tmax.x, tmax.y), tmax.z);
    hitT = 1e9;
    if (tf < max(tn, 0.0) || tn <= 0.0) {
        return 0.0;
    }
    vec3 p = ro + rd * tn;
    vec3 dd = min(p - bmin, bmax - p);
    float w = tn * 0.0015 + 0.12;
    hitT = tn;
    float e = 1.0 - smoothstep(w * 0.5, w, second(dd));
    float floors = 1.0 - smoothstep(w * 0.3, w * 0.6, abs(fract((p.y - bmin.y) / 12.0 + 0.5) - 0.5) * 12.0);
    return max(e, floors * 0.3);
}

vec3 room(vec3 ro, vec3 rd, out vec3 emit, out float tHit) {
    // inside of a box: exit distance
    vec3 bmin = vec3(-ROOM, -1.0, -ROOM);
    vec3 bmax = vec3(ROOM, Lift + ROOM_TOP, ROOM);
    vec3 inv = 1.0 / rd;
    vec3 t1 = max((bmin - ro) * inv, (bmax - ro) * inv);
    float tf = min(min(t1.x, t1.y), t1.z);
    vec3 p = ro + rd * tf;
    tHit = tf;
    vec2 wp = abs(p.x) > ROOM - 0.01 ? p.zy : (abs(p.z) > ROOM - 0.01 ? p.xy : p.xz);
    float g = n_grid(wp / 16.0, 1.0) * 0.28 + n_grid(wp / 64.0, 1.6) * 0.5;
    emit = G * g * exp(-tf * 0.0025);
    // rows of identical columns along the walls
    float col = 0.0;
    float best = 1e9;
    int sides = Extra.w > 0.5 ? 0 : 4;
    for (int s = 0; s < sides; s++) {
        for (int i = 0; i < 6; i++) {
            float a = -150.0 + float(i) * 60.0;
            vec3 c = s == 0 ? vec3(a, 0.0, 165.0) : (s == 1 ? vec3(a, 0.0, -165.0) : (s == 2 ? vec3(165.0, 0.0, a) : vec3(-165.0, 0.0, a)));
            float t;
            float e = boxWire(ro, rd, c - vec3(7.0, 0.0, 7.0), c + vec3(7.0, Lift + 120.0, 7.0), t);
            if (e > 0.0 && t < best) {
                best = t;
                col = e;
            }
        }
    }
    emit = mix(emit, G * col * 0.9, step(0.001, col));
    // a fixed status band on the walls (not moving: managed space)
    float band = (1.0 - smoothstep(0.0, 0.6, abs(p.y - Lift - 40.0))) * step(ROOM - 0.01, max(abs(p.x), abs(p.z)));
    emit += G * band * 0.5;
    return tint(vec3(0.0, 0.004, 0.0015));
}

// ---- mid layer: terrain snapped to an exact lattice
vec3 terrainLayer(vec3 q, float distH, out vec3 emit) {
    vec3 fw = max(fwidth(q), vec3(1e-4));
    vec3 di = abs(q - floor(q + 0.5)) / fw;
    float edge1 = 1.0 - smoothstep(0.6, 1.5, second(di));
    vec3 q8 = q / 8.0;
    vec3 di8 = abs(q8 - floor(q8 + 0.5)) / max(fwidth(q8), vec3(1e-4));
    float edge8 = 1.0 - smoothstep(0.6, 1.8, second(di8));
    float fade = exp(-max(distH - Region.z, 0.0) * 0.015);
    emit = G * (edge1 * 0.25 + edge8 * 0.6) * fade;
    return tint(vec3(0.0, 0.007, 0.003));
}

void main() {
    vec2 uv = texCoord;
    bool glowPass = Region.w > 0.5;
    float H = Region.x;
    float nearR = Region.z;
    float farR = Extra.y;

    vec3 ro = EyeRel;
    float d = texture(DepthSampler, uv).r;
    if (WaterMode > 0.5 && d >= texture(PreDepthSampler, uv).r - 1e-6) {
        discard;
    }
    bool sky = d >= SKY_DEPTH;
    vec3 rel = posFromDepth(uv, d);
    vec3 rd = normalize(posFromDepth(uv, 0.99) - ro);
    vec3 q = rel - OriginRel;
    float distH = sky ? 1e6 : length(q.xz);
    float sceneT = sky ? 1e9 : length(rel - ro);
    vec3 real = texture(DiffuseSampler, uv).rgb;

    vec3 ros = ro - OriginRel;
    vec3 base;
    vec3 emit;
    float outDepth;
    vec3 hitQ;
    float tPlane = rd.y < -1e-4 ? (OriginRel.y - ro.y) / rd.y : -1.0;
    bool keep = !sky && distH >= nearR && distH < farR;
    if (keep && (tPlane <= 0.0 || sceneT < tPlane)) {
        base = terrainLayer(q, distH, emit);
        outDepth = d;
        hitQ = q;
    } else if (tPlane > 0.0 && length((ros + rd * tPlane).xz) < ROOM) {
        vec3 hq = ros + rd * tPlane;
        base = floorLayer(hq.xz, tPlane, emit);
        outDepth = depthFromPos(ro + rd * tPlane);
        hitQ = hq;
    } else {
        float tHit;
        base = room(ros, rd, emit, tHit);
        outDepth = 1.0;
        hitQ = ros + rd * min(tHit, 400.0);
    }

    // cube region (Chebyshev distance): regular boundary
    vec3 hc = abs(hitQ);
    float cheb = max(max(hc.x, hc.z), max(hitQ.y - Lift, 0.0) * 1.2);
    vec3 rc = abs(q);
    float chebReal = sky ? 1e6 : max(max(rc.x, rc.z), max(q.y - Lift, 0.0) * 1.2);
    float dd = min(cheb, chebReal);
    float m = step(dd, H) * step(0.01, H);

    // the front: a wall of regular grid lines
    float front = (1.0 - smoothstep(0.0, 2.0 + H * 0.01, abs(dd - H))) * Region.y;
    float wallLines = line1(hitQ.y * 0.5, 1.0) + line1((hitQ.x + hitQ.z) * 0.5, 1.0);
    vec3 frontCol = (G * (0.6 + wallLines) + vec3(0.6)) * front;

    // collision with a Null cyber space: the regular space deletes the irregular one tile by tile
    vec3 realCol = real;
    vec3 breakEmit = vec3(0.0);
    if (Extra.x > 0.5 && H > 0.01) {
        vec3 tp = hitQ / TILE;
        vec3 tid = floor(tp);
        vec3 tcen = (tid + 0.5) * TILE;
        float tD = max(max(abs(tcen.x), abs(tcen.z)), abs(tcen.y) * 1.4);
        float hsh = n_hash12(tid.xz + tid.y * 7.13);
        // >1 overwritten, 0..1 being torn out, <0 still Null space
        float local = (H - tD) / TILE + 0.6 - hsh * 1.6;
        vec3 ft = abs(fract(tp) - 0.5);
        float box = max(ft.x, ft.z);
        float tileLine = smoothstep(0.455, 0.5, box);
        m = step(1.0, local);
        if (local >= 1.0) {
            // freshly written tiles still show their border for a moment
            breakEmit += mix(G, vec3(1.0), 0.6) * tileLine * clamp(2.0 - local, 0.0, 1.0) * 1.4;
        } else if (local > 0.0) {
            m = 0.0;
            float k = local;
            // the Null fragment shrinks, drops and flickers before it is gone
            float size = 0.5 * (1.0 - k * 0.85);
            float inTile = step(box, size);
            vec2 off = vec2((hsh - 0.5) * 0.03 * k, -k * k * 0.09);
            vec3 frag = texture(DiffuseSampler, uv + off).rgb;
            float flick = step(0.72, n_hash12(tid.xz + tid.y + floor(Time * 24.0)));
            frag = mix(frag, vec3(1.0) - frag, flick);
            float fragEdge = smoothstep(size - 0.05, size, box) * inTile;
            realCol = frag * inTile * (1.0 - k * 0.5);
            // behind the fragment: black void with the green lattice already being written
            vec3 vgrid = G * n_grid(hitQ.xz, 1.0) * 0.35 * k;
            realCol += vgrid * (1.0 - inTile);
            breakEmit += vec3(1.0) * tileLine * (1.0 - k) * 2.2
                       + mix(G, vec3(1.0), 0.5) * fragEdge * 1.6
                       + vgrid * (1.0 - inTile);
        } else if (local > -3.5) {
            // ahead of the front: the Null space cracks under the pressure
            float sN = clamp(1.0 + local / 3.5, 0.0, 1.0);
            vec3 vv = n_voronoi(hitQ.xz * 0.22 + tid.y * 3.1);
            float crack = (1.0 - smoothstep(0.0, 0.035 + 0.05 * sN, vv.x)) * step(n_hash12(vv.yz), sN);
            vec2 tear = vec2(0.006 * sN * (hsh - 0.5), 0.0);
            realCol.r = texture(DiffuseSampler, uv + tear).r;
            realCol.b = texture(DiffuseSampler, uv - tear).b;
            realCol *= 1.0 - 0.35 * sN;
            realCol = mix(realCol, vec3(0.0), crack * 0.9);
            breakEmit += mix(G, vec3(1.0), 0.4) * crack * sN * 1.3 + G * tileLine * sN * sN * 0.7;
        }
        // screen-space glitch blocks along the front
        float band = 1.0 - smoothstep(0.0, TILE * 1.5, abs(dd - H));
        vec3 gc = floor(hitQ / 1.5);
        float hb = n_hash13(gc + floor(Time * 8.0) * 1.3);
        if (hb < 0.1 * band) {
            vec3 gf = abs(fract(hitQ / 1.5) - 0.5);
            float gmx = max(gf.x, max(gf.y, gf.z));
            float gmn = min(gf.x, min(gf.y, gf.z));
            float ge = smoothstep(0.42, 0.5, gf.x + gf.y + gf.z - gmx - gmn);
            breakEmit += (hb < 0.04 * band ? vec3(1.0) : G) * (0.25 + ge);
        }
    }

    vec3 col = mix(realCol, base + emit, m) + frontCol + breakEmit;
    vec3 em = emit * m + frontCol + breakEmit;
    // deletion pulses brighten the whole grid for an instant
    em += emit * m * Extra.z * 0.8;
    col += emit * m * Extra.z * 0.8;
    float depthOut = m > 0.5 ? outDepth : d;

    gl_FragDepth = min(depthOut, 1.0);
    if (glowPass) {
        float fd = texture(FinalDepthSampler, uv).r;
        float lf = fd >= SKY_DEPTH ? 1e9 : length(posFromDepth(uv, fd) - ro);
        float lc = depthOut >= SKY_DEPTH ? 1e9 : length(posFromDepth(uv, depthOut) - ro);
        float vis = lf < lc * 0.995 - 0.05 ? 0.0 : 1.0;
        fragColor = vec4(em * vis, 1.0);
    } else if (WaterMode > 0.5) {
        fragColor = vec4(mix(col, realCol, 0.2 * m), 1.0);
    } else {
        fragColor = vec4(col, 1.0);
    }
}
