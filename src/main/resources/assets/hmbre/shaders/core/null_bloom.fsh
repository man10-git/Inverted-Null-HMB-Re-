#version 150

uniform sampler2D Bloom0;
uniform sampler2D Bloom1;
uniform sampler2D Bloom2;
uniform sampler2D Bloom3;
uniform vec4 Intensity;

in vec2 texCoord;
out vec4 fragColor;

void main() {
    vec3 c = texture(Bloom0, texCoord).rgb * Intensity.x
           + texture(Bloom1, texCoord).rgb * Intensity.y
           + texture(Bloom2, texCoord).rgb * Intensity.z
           + texture(Bloom3, texCoord).rgb * Intensity.w;
    // soft knee so stacked glows stay inside LDR without flat clipping
    c = c / (1.0 + max(max(c.r, c.g), c.b) * 0.35);
    fragColor = vec4(c, 1.0);
}
