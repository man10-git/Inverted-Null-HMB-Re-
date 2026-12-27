// Shared helpers for the Inverted Null shaders.

float n_hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

vec2 n_hash22(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.xx + p3.yz) * p3.zy);
}

float n_hash13(vec3 p3) {
    p3 = fract(p3 * 0.1031);
    p3 += dot(p3, p3.zyx + 31.32);
    return fract((p3.x + p3.y) * p3.z);
}

float n_vnoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(n_hash12(i), n_hash12(i + vec2(1.0, 0.0)), f.x),
               mix(n_hash12(i + vec2(0.0, 1.0)), n_hash12(i + vec2(1.0, 1.0)), f.x), f.y);
}

// Voronoi border distance (x) and cell id (yz). Inigo Quilez' two-pass method.
vec3 n_voronoi(vec2 x) {
    vec2 n = floor(x);
    vec2 f = fract(x);
    vec2 mg = vec2(0.0);
    vec2 mr = vec2(0.0);
    float md = 8.0;
    for (int j = -1; j <= 1; j++) {
        for (int i = -1; i <= 1; i++) {
            vec2 g = vec2(float(i), float(j));
            vec2 o = n_hash22(n + g);
            vec2 r = g + o - f;
            float d = dot(r, r);
            if (d < md) {
                md = d;
                mr = r;
                mg = g;
            }
        }
    }
    md = 8.0;
    for (int j = -2; j <= 2; j++) {
        for (int i = -2; i <= 2; i++) {
            vec2 g = mg + vec2(float(i), float(j));
            vec2 o = n_hash22(n + g);
            vec2 r = g + o - f;
            if (dot(mr - r, mr - r) > 0.00001) {
                md = min(md, dot(0.5 * (mr + r), normalize(r - mr)));
            }
        }
    }
    return vec3(md, n + mg);
}

// Anti-aliased grid line intensity (1 on the line). w = line width in pixels.
float n_grid(vec2 p, float w) {
    vec2 fw = max(fwidth(p), vec2(1e-5));
    vec2 g = abs(fract(p - 0.5) - 0.5) / fw;
    float l = min(g.x, g.y);
    // fade out when the grid gets denser than a pixel
    float density = clamp(1.0 - max(fw.x, fw.y) * 2.5, 0.0, 1.0);
    return (1.0 - clamp(l / w, 0.0, 1.0)) * density;
}

float n_lum(vec3 c) {
    return dot(c, vec3(0.299, 0.587, 0.114));
}
