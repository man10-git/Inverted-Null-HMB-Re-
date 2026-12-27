#version 150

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
    return fract(sin(dot(value, vec2(39.3, 113.5))) * 24634.6345);
}

void main() {
    vec4 base = vertexColor * ColorModulator;
    float gridX = 1.0 - smoothstep(0.0, 0.055, abs(fract(texCoord0.x * 14.0) - 0.5));
    float gridY = 1.0 - smoothstep(0.0, 0.055, abs(fract(texCoord0.y * 14.0) - 0.5));
    float grid = max(gridX, gridY);
    float scanPosition = abs(fract(texCoord0.y * 3.0 - GameTime * 0.32) - 0.5);
    float scan = 1.0 - smoothstep(0.0, 0.09, scanPosition);
    float dataLine = step(0.985, hash21(floor(texCoord0 * 32.0) + floor(GameTime * 4.0)));

    // hexagonal cells with a pulse running outward from the centre of the surface
    vec2 hp = texCoord0 * vec2(18.0, 18.0 * 1.1547);
    vec2 hr = vec2(1.0, 1.7320508);
    vec2 ha = mod(hp, hr) - hr * 0.5;
    vec2 hb = mod(hp - hr * 0.5, hr) - hr * 0.5;
    vec2 hg = dot(ha, ha) < dot(hb, hb) ? ha : hb;
    vec2 hq = abs(hg);
    float hexD = max(dot(hq, normalize(vec2(1.0, 1.7320508))), hq.x);
    float hexEdge = smoothstep(0.42, 0.5, hexD);
    float pulse = 1.0 - smoothstep(0.0, 0.08, abs(fract(length(texCoord0 - 0.5) * 2.5 - GameTime * 0.6) - 0.5));
    vec3 color = base.rgb * (0.85 + grid * 0.25 + hexEdge * 0.9 + scan * 0.75 + dataLine * 0.5 + pulse * 0.6);
    color += vec3(0.0, 0.08, 0.035) * scan;
    float alpha = base.a * (0.7 + grid * 0.15 + hexEdge * 0.45 + scan * 0.18 + pulse * 0.2);
    if (alpha < 0.008) discard;

    float fog = smoothstep(FogStart, FogEnd, vertexDistance);
    fragColor = vec4(mix(color, FogColor.rgb, fog), alpha);
}
