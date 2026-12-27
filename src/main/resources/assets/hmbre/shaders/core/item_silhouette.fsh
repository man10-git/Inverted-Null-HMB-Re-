#version 150

// Flat silhouette of a model (preview outlines): one solid colour wherever the texture is opaque.

uniform sampler2D Sampler0;
uniform vec4 OutlineColor;

in vec4 vertexColor;
in vec2 texCoord0;

out vec4 fragColor;

void main() {
    if (texture(Sampler0, texCoord0).a < 0.1) discard;
    fragColor = OutlineColor;
}
