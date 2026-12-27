#version 150

uniform sampler2D DiffuseSampler;
uniform vec2 Dir;

in vec2 texCoord;
out vec4 fragColor;

void main() {
    // 9-tap gaussian using linear sampling (17 effective taps)
    vec3 c = texture(DiffuseSampler, texCoord).rgb * 0.2270270270;
    c += texture(DiffuseSampler, texCoord + Dir * 1.3846153846).rgb * 0.3162162162;
    c += texture(DiffuseSampler, texCoord - Dir * 1.3846153846).rgb * 0.3162162162;
    c += texture(DiffuseSampler, texCoord + Dir * 3.2307692308).rgb * 0.0702702703;
    c += texture(DiffuseSampler, texCoord - Dir * 3.2307692308).rgb * 0.0702702703;
    fragColor = vec4(c, 1.0);
}
