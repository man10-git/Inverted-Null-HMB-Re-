#version 150

uniform sampler2D Sampler0;
uniform vec4 ColorModulator;
uniform vec4 FogColor;
uniform float FogStart;
uniform float FogEnd;
uniform float GameTime;

in float vertexDistance;
in vec4 vertexColor;
in vec2 texCoord0;

out vec4 fragColor;

float hash21(vec2 value) {
    return fract(sin(dot(value, vec2(127.1, 311.7))) * 43758.5453123);
}

void main() {
    vec4 texel = texture(Sampler0, texCoord0);
    if (texel.a < 0.02) discard;

    float scanPosition = abs(fract(texCoord0.y * 6.0 - GameTime * 0.42) - 0.5);
    float scan = 1.0 - smoothstep(0.0, 0.075, scanPosition);
    float gridX = step(0.94, fract(texCoord0.x * 24.0));
    float gridY = step(0.94, fract(texCoord0.y * 24.0));
    float noise = step(0.965, hash21(floor(texCoord0 * 48.0) + floor(GameTime * 5.0)));

    vec4 base = texel * vertexColor * ColorModulator;
    float boost = scan * 0.45 + (gridX + gridY) * 0.18 + noise * 0.25;
    vec3 color = base.rgb * (1.0 + boost) + vec3(0.0, 0.08, 0.025) * scan;
    float alpha = base.a * (0.9 + scan * 0.1);
    if (alpha < 0.01) discard;

    float fog = smoothstep(FogStart, FogEnd, vertexDistance);
    fragColor = vec4(mix(color, FogColor.rgb, fog), alpha);
}
