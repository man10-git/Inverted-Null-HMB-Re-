#version 150

// OVERRIDE item: scanline filter + a thin dark outline, drawn over the normal item model.

uniform sampler2D Sampler0;
uniform vec4 ColorModulator;
uniform float GameTime;

in vec4 vertexColor;
in vec2 texCoord0;
flat in vec4 spriteRect;

// opacity of the texel at offset o, 0 outside this quad's sprite (never the atlas neighbours)
float opaqueAt(vec2 uv, vec2 px, vec2 o) {
    vec2 cell = floor(uv / px) + o;
    if (spriteRect.z > 0.5 && (cell.x < spriteRect.x || cell.y < spriteRect.y
            || cell.x >= spriteRect.x + spriteRect.z || cell.y >= spriteRect.y + spriteRect.w)) {
        return 0.0;
    }
    return step(0.1, texture(Sampler0, (cell + 0.5) * px).a);
}

out vec4 fragColor;

void main() {
    vec2 px = 1.0 / vec2(textureSize(Sampler0, 0));
    float a = texture(Sampler0, texCoord0).a;
    float t = GameTime * 1200.0;

    vec3 col;
    float alpha;
    if (a > 0.1) {
        // scanline filter (screen space), slowly rolling
        float scan = step(0.5, fract(gl_FragCoord.y / 3.0 - t * 0.6));
        col = vec3(0.0, 0.05, 0.015);
        alpha = scan < 0.5 ? 0.38 : 0.0;
    } else {
        // hairline outline: ~1 screen pixel wide, hugging the edge of the neighbouring opaque texels
        vec2 tp = texCoord0 / px;
        vec2 f = fract(tp);
        vec2 pw = max(fwidth(tp), vec2(1e-4));   // texels per screen pixel
        float dist = 9.0;
        if (opaqueAt(texCoord0, px, vec2(-1.0, 0.0)) > 0.5) dist = min(dist, f.x / pw.x);
        if (opaqueAt(texCoord0, px, vec2(1.0, 0.0)) > 0.5) dist = min(dist, (1.0 - f.x) / pw.x);
        if (opaqueAt(texCoord0, px, vec2(0.0, -1.0)) > 0.5) dist = min(dist, f.y / pw.y);
        if (opaqueAt(texCoord0, px, vec2(0.0, 1.0)) > 0.5) dist = min(dist, (1.0 - f.y) / pw.y);
        for (int i = 0; i < 4; i++) {
            vec2 o = vec2(i == 0 || i == 2 ? -1.0 : 1.0, i < 2 ? -1.0 : 1.0);
            if (opaqueAt(texCoord0, px, o) > 0.5) {
                vec2 c = vec2(o.x < 0.0 ? f.x : 1.0 - f.x, o.y < 0.0 ? f.y : 1.0 - f.y) / pw;
                dist = min(dist, length(c));
            }
        }
        // dist is in screen pixels: a bright 1px line and a faint second pixel of glow
        float line = 1.0 - smoothstep(0.9, 1.3, dist);
        float glow = (1.0 - smoothstep(1.3, 2.4, dist)) * 0.3;
        float pulse = 0.85 + 0.15 * sin(t * 4.0);
        col = vec3(0.45, 1.0, 0.65) * pulse;
        alpha = max(line, glow);
    }
    if (vertexColor.r < 0.5) { // switched to the thorough erase: purple
        col = vec3(col.g * 0.55 + col.b * 0.45, col.r, col.g);
    }
    alpha *= vertexColor.a * ColorModulator.a;
    if (alpha < 0.01) discard;
    fragColor = vec4(col, alpha);
}
