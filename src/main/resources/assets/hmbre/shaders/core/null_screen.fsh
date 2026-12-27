#version 150

#moj_import <hmbre:null_common.glsl>

// Screen-space finishing: impact frame (black & white, inverted), radial burst, radial blur,
// shockwave refraction, chromatic aberration and digital glitch slicing.

uniform sampler2D DiffuseSampler;
uniform vec4 Impact;   // x B/W impact amount, y invert (0/1), z radial blur, w radial burst
uniform vec2 Center;   // screen uv of the source
uniform vec4 Shock;    // x radius (uv, aspect corrected), y strength, z grayscale, w chroma
uniform vec4 Glitch;   // x slicing amount, y block noise, z vignette, w scanlines
uniform vec3 Accent;
uniform vec3 Accent2;
uniform float Time;
uniform float Aspect;
uniform sampler2D DepthSampler;
uniform mat4 InvViewProj;
uniform mat4 ViewProj;
uniform vec3 EyeRel;
uniform vec4 Sphere;   // shockwave sphere: xyz centre (camera relative), w radius
uniform vec4 SphereP;  // x strength, y shell thickness, z grid density
uniform vec3 AnchorRel; // Null position relative to the camera (world anchor for noise)

vec3 sPos(vec2 uv, float d) {
    vec4 p = InvViewProj * vec4(uv * 2.0 - 1.0, d * 2.0 - 1.0, 1.0);
    return p.xyz / p.w;
}

vec2 sProj(vec3 p) {
    vec4 c = ViewProj * vec4(p, 1.0);
    return c.xy / c.w * 0.5 + 0.5;
}

in vec2 texCoord;
out vec4 fragColor;

void main() {
    vec2 uv = texCoord;

    // --- glitch slicing
    if (Glitch.x > 0.0) {
        float band = floor(uv.y * 48.0);
        float st = floor(Time * 30.0);
        float h = n_hash12(vec2(band, st));
        if (h < Glitch.x * 0.35) {
            uv.x += (n_hash12(vec2(band, st + 7.0)) - 0.5) * 0.12 * Glitch.x;
        }
        float h2 = n_hash12(vec2(floor(uv.y * 9.0), st * 0.5));
        if (h2 < Glitch.x * 0.15) {
            uv.y += (n_hash12(vec2(st, 3.0)) - 0.5) * 0.03;
        }
    }

    vec2 d = uv - Center;
    vec2 da = vec2(d.x * Aspect, d.y);
    float dist = length(da);
    vec2 dir = dist > 1e-5 ? da / dist : vec2(0.0);
    vec2 dirUv = vec2(dir.x / Aspect, dir.y);

    // --- shockwave: a real sphere in world space (refraction + lit shell + where it cuts terrain)
    vec3 shellCol = vec3(0.0);
    if (SphereP.x > 0.0 && Sphere.w > 0.0) {
        vec3 ro = EyeRel;
        vec3 rd = normalize(sPos(texCoord, 0.99) - ro);
        float dep = texture(DepthSampler, texCoord).r;
        float sceneT = dep >= 0.99999 ? 1e9 : length(sPos(texCoord, dep) - ro);
        vec3 oc = ro - Sphere.xyz;
        float b = dot(oc, rd);
        float c = dot(oc, oc) - Sphere.w * Sphere.w;
        float h = b * b - c;
        float th = SphereP.y;
        if (h > 0.0) {
            float sq = sqrt(h);
            for (int k = 0; k < 2; k++) {
                float t = k == 0 ? -b - sq : -b + sq;
                if (t <= 0.0 || t > sceneT) {
                    continue;
                }
                vec3 p = ro + rd * t;
                vec3 n = normalize(p - Sphere.xyz);
                float facing = abs(dot(n, rd));
                float fres = pow(1.0 - facing, 2.5);
                // latitude / longitude lattice on the shell: reads as a sphere from any angle
                float lat = asin(clamp(n.y, -1.0, 1.0));
                float lon = atan(n.z, n.x);
                vec2 g = vec2(lon, lat) / 3.14159 * SphereP.z;
                vec2 fw = max(fwidth(g), vec2(1e-4));
                vec2 gg = abs(fract(g - 0.5) - 0.5) / fw;
                float grid = (1.0 - clamp(min(gg.x, gg.y) / 1.3, 0.0, 1.0)) * clamp(1.0 - max(fw.x, fw.y) * 3.0, 0.0, 1.0);
                float side = k == 0 ? 1.0 : 0.45;
                // refraction toward the projected normal
                vec2 nUv = sProj(p + n * 0.6) - sProj(p);
                uv -= nUv * (0.6 + 2.0 * fres) * SphereP.x * side * 0.35;
                shellCol += (vec3(1.0) * fres * 0.9 + Accent * grid * 0.7 * (0.35 + fres)) * SphereP.x * side;
            }
        }
        if (dep < 0.99999) {
            // the sphere slicing through the ground / terrain
            vec3 sp = sPos(texCoord, dep);
            float sd = abs(length(sp - Sphere.xyz) - Sphere.w);
            shellCol += (vec3(1.0) * 0.8 + Accent) * exp(-sd * 3.0 / max(th, 0.05)) * SphereP.x;
        }
    }

    // --- chromatic aberration (radial)
    vec3 col;
    float ca = Shock.w * 0.012 * (0.3 + dist);
    col.r = texture(DiffuseSampler, uv + dirUv * ca).r;
    col.g = texture(DiffuseSampler, uv).g;
    col.b = texture(DiffuseSampler, uv - dirUv * ca).b;

    // --- radial blur toward the source
    if (Impact.z > 0.0) {
        vec3 acc = col;
        float total = 1.0;
        for (int i = 1; i < 18; i++) {
            float k = float(i) / 18.0;
            vec2 suv = uv - d * k * Impact.z * 0.35;
            float wgt = 1.0 - k * 0.6;
            acc += texture(DiffuseSampler, suv).rgb * wgt;
            total += wgt;
        }
        col = mix(col, acc / total, clamp(Impact.z * 1.5, 0.0, 1.0));
    }

    // --- block noise
    // corrupted voxels that live in the world (not squares stuck to the screen)
    if (Glitch.y > 0.0) {
        float dz = texture(DepthSampler, uv).r;
        if (dz < 0.99999) {
            vec3 wp = sPos(uv, dz) - AnchorRel;
            vec3 cell = floor(wp / 1.25);
            float hb = n_hash13(cell + floor(Time * 7.0) * 2.3);
            if (hb < Glitch.y * 0.02 && length(wp) < 70.0) {
                vec3 f = abs(fract(wp / 1.25) - 0.5);
                float mx = max(f.x, max(f.y, f.z));
                float mn = min(f.x, min(f.y, f.z));
                float edge = smoothstep(0.4, 0.5, f.x + f.y + f.z - mx - mn);
                vec3 inner = hb < Glitch.y * 0.008 ? vec3(0.0) : vec3(1.0) - col;
                col = mix(inner, Accent2 * 1.4, edge);
            }
        }
    }

    col += shellCol;

    // --- grayscale
    float l = n_lum(col);
    col = mix(col, vec3(l), clamp(Shock.z, 0.0, 1.0));

    // --- impact frame: hard black/white with optional inversion and radial burst
    if (Impact.x > 0.0) {
        float a = atan(da.y, da.x);
        float spoke = n_hash12(vec2(floor(a * 70.0), 3.0));
        float burst = step(0.78, spoke) * smoothstep(0.05, 0.45, dist) * Impact.w;
        float bw = step(0.42, l);
        float edge = clamp(length(vec2(dFdx(l), dFdy(l))) * 18.0, 0.0, 1.0);
        bw = max(bw, edge);
        bw = max(bw, burst);
        if (Impact.y > 0.5) {
            bw = 1.0 - bw;
        }
        col = mix(col, vec3(bw), Impact.x);
    } else if (Impact.w > 0.0) {
        float a = atan(da.y, da.x);
        float spoke = n_hash12(vec2(floor(a * 70.0), floor(Time * 12.0)));
        float burst = step(0.84, spoke) * smoothstep(0.08, 0.6, dist);
        col = mix(col, vec3(1.0), burst * Impact.w * 0.7);
    }

    // --- scanlines + vignette
    if (Glitch.w > 0.0) {
        col *= 1.0 - Glitch.w * 0.12 * step(0.5, fract(gl_FragCoord.y * 0.5));
    }
    if (Glitch.z > 0.0) {
        float v = smoothstep(0.35, 1.05, length((texCoord - 0.5) * vec2(Aspect, 1.0)) / Aspect * 1.6);
        col *= 1.0 - v * Glitch.z;
    }
    fragColor = vec4(col, 1.0);
}
