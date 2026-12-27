#version 150

in vec3 Position;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    // push to the far plane: this "opens" the ground so what lies below becomes visible
    gl_Position.z = gl_Position.w * 0.999999;
}
