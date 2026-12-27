#version 150

#moj_import <hmbre:null_common.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform float GameTime;

out vec4 vParams;
out vec2 vUv;
out vec3 vNormal;

void main() {
    float t = GameTime * 1200.0;
    float phase = Color.r * 4.0;
    float glitch = Color.g;
    vec3 pos = Position;
    // contour collapse: vertices snap away in blocky steps
    float jitter = glitch * 0.10 + clamp(phase - 3.3, 0.0, 0.7) * 0.07;
    if (jitter > 0.0) {
        float st = floor(t * 14.0);
        vec2 cell = floor(UV0 * 16.0);
        float h = n_hash12(cell + st);
        if (h > 0.55) {
            pos += (vec3(n_hash12(cell + st + 1.7), n_hash12(cell + st + 2.3), n_hash12(cell + st + 3.1)) - 0.5) * jitter * 2.0;
        }
    }
    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);
    vParams = Color;
    vUv = UV0;
    vNormal = Normal;
}
