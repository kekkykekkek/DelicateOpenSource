#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:light.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
layout(location = 3) in ivec2 UV1;
layout(location = 4) in ivec2 UV2;
layout(location = 5) in vec3 Normal;

layout(location = 0) out vec4 vertexColor;
layout(location = 1) out vec4 shadedColor;
layout(location = 2) out vec2 texCoord0;
layout(location = 3) out vec3 viewPosition;
layout(location = 4) out vec3 viewNormal;
// Camera-relative world position: entity vertices are already offset from the camera.
layout(location = 5) out vec3 worldPosition;

// Chams draws at full brightness with no hurt overlay, so the overlay (UV1) and
// light (UV2) coordinates are free to carry the style; see ChamsStyle.pack.
layout(location = 6) flat out ivec2 styleA;
layout(location = 7) flat out ivec2 styleB;

// Where this vertex sits on its quad, (0,0) to (1,1): entity models are quads, four vertices each,
// so a line pass can keep just the quad's edges instead of the triangles' diagonals.
layout(location = 8) out vec2 quadCorner;

void main() {
    vec4 view = ModelViewMat * vec4(Position, 1.0);
    gl_Position = ProjMat * view;

    viewPosition = view.xyz;
    viewNormal = mat3(ModelViewMat) * Normal;
    worldPosition = Position;

    vertexColor = Color;
    shadedColor = minecraft_mix_light(Light0_Direction, Light1_Direction, Normal, Color);
    texCoord0 = UV0;

    styleA = UV1;
    styleB = UV2;

    int corner = gl_VertexIndex & 3;
    quadCorner = vec2((corner == 1 || corner == 2) ? 1.0 : 0.0, corner >= 2 ? 1.0 : 0.0);
}
