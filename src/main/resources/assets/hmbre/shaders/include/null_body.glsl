// Inverted Null body surface. Vertex color carries per-entity parameters:
//   r = phase / 4 (continuous), g = glitch 0..1, b = dissolve 0..1, a = alpha (<1 = afterimage)

// OVERRIDE control: every phase colour is overwritten with the sword's green
uniform float Dominance;
// debug Null: rgb = current rainbow colour, a = amount
uniform vec4 Rainbow;

vec3 n_dominate(vec3 c) {
    float m = max(c.r, max(c.g, c.b));
    c = mix(c, Rainbow.rgb * min(m, 1.2), Rainbow.a);
    return mix(c, vec3(0.16, 1.0, 0.42) * m, Dominance);
}

vec3 n_accent_raw(float phase);

vec3 n_accent(float phase) {
    return n_dominate(n_accent_raw(phase));
}

vec3 n_accent_raw(float phase) {
    vec3 c0 = vec3(0.92, 0.95, 1.00);   // white
    vec3 c1 = vec3(0.62, 0.84, 1.00);   // pale blue
    vec3 c2 = vec3(0.15, 0.95, 1.00);   // cyan
    vec3 c3 = vec3(1.00, 0.18, 0.86);   // magenta
    vec3 c4 = vec3(0.82, 0.04, 0.38);   // red-purple
    if (phase < 1.0) return mix(c0, c1, phase);
    if (phase < 2.0) return mix(c1, c2, phase - 1.0);
    if (phase < 3.0) return mix(c2, c3, phase - 2.0);
    return mix(c3, c4, clamp(phase - 3.0, 0.0, 1.0));
}

// returns false when the fragment must be discarded
bool n_body(vec4 tex, vec2 uv, vec4 params, vec3 normal, float t, out vec3 base, out vec3 emit) {
    float phase = params.r * 4.0;
    float glitch = params.g;
    float dissolve = params.b;
    vec2 texel = uv * 64.0;
    vec3 acc = n_accent(phase);
    base = tex.rgb;
    emit = vec3(0.0);

    // dissolve (emergence / death): the body is assembled from / broken into pixels
    if (dissolve > 0.0) {
        float h = n_hash12(floor(texel) + 0.5);
        if (h < dissolve) {
            return false;
        }
        if (h < dissolve + 0.09) {
            emit += acc * 1.6;
            base = vec3(0.0);
        }
    }

    // phase 1: thin white lines run across the body
    float p1 = clamp(phase - 0.5, 0.0, 1.0);
    if (p1 > 0.0) {
        float y = texel.y * 0.25 - t * 0.35;
        float row = fract(y);
        float ln = 1.0 - smoothstep(0.0, 0.07, abs(row - 0.5));
        ln *= step(0.45, n_hash12(vec2(floor(texel.x / 2.0), floor(y))));
        emit += vec3(0.85, 0.95, 1.0) * ln * 0.75 * p1;
    }

    // phase 2: fine crack pattern with pale light
    float p2 = clamp(phase - 1.5, 0.0, 1.0);
    if (p2 > 0.0) {
        vec3 v = n_voronoi(texel * 0.22);
        float c = 1.0 - smoothstep(0.02, 0.08, v.x);
        emit += acc * c * 1.3 * p2;
        base = mix(base, base * 0.55, c * p2);
    }

    // phase 3: parts of the body go missing, cyan / magenta noise at the holes
    float p3 = clamp(phase - 2.5, 0.0, 1.0);
    if (p3 > 0.0) {
        vec2 cell = floor(texel / 2.0);
        float st = floor(t * 3.0 + n_hash12(cell) * 5.0);
        float h = n_hash12(cell + st * 0.71);
        if (h < 0.16 * p3) {
            return false;
        }
        if (h < 0.25 * p3) {
            emit += (h < 0.205 * p3 ? vec3(0.1, 1.0, 1.0) : vec3(1.0, 0.1, 0.85)) * 1.1;
            base *= 0.15;
        }
    }

    // phase 4: the inversion can no longer be held - white flips to black, red-purple noise
    float p4 = clamp(phase - 3.4, 0.0, 1.0);
    if (p4 > 0.0) {
        float n = n_vnoise(texel * 0.14 + vec2(t * 0.35, t * 0.1));
        float inv = smoothstep(0.42, 0.5, n) * p4;
        base = mix(base, vec3(1.0) - base * 0.95, inv);
        float rn = n_hash12(floor(texel) + floor(t * 12.0));
        if (rn > 0.92) {
            emit += vec3(0.85, 0.05, 0.42) * p4 * 1.2;
        }
        float edge = 1.0 - smoothstep(0.0, 0.03, abs(n - 0.46));
        emit += vec3(0.85, 0.05, 0.42) * edge * p4;
    }

    // hit / emergence glitch: parts turn into digital noise
    if (glitch > 0.0) {
        vec2 bc = floor(texel / 4.0);
        float st = floor(t * 20.0);
        float h = n_hash12(bc + st);
        if (h < glitch * 0.55) {
            float n2 = n_hash12(floor(texel) + st);
            base = vec3(step(0.5, n2));
            emit += acc * step(0.82, n2) * 1.2;
        }
    }

    float shade = mix(0.74, 1.0, clamp(normal.y * 0.5 + 0.5, 0.0, 1.0));
    base *= shade;
    return true;
}
