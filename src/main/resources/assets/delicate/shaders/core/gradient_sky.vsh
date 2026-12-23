#version 330

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>

// The vertex layout is vanilla's End sky cube, reused as is: only the position is read.
in vec3 Position;
in vec2 UV0;
in vec4 Color;

// The cube sits at the camera, so a corner's position is the direction it looks along.
out vec3 skyDirection;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    skyDirection = Position;
}
