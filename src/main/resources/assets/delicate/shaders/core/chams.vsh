#version 330

#moj_import <minecraft:light.glsl>
#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

out vec4 vertexColor;
out vec4 shadedColor;
out vec2 texCoord0;
out vec3 viewPosition;
out vec3 viewNormal;
// Camera-relative world position: entity vertices are already offset from the camera.
out vec3 worldPosition;

// Chams draws at full brightness with no hurt overlay, so the overlay (UV1) and
// light (UV2) coordinates are free to carry the style; see ChamsStyle.pack.
flat out ivec2 styleA;
flat out ivec2 styleB;

// Where this vertex sits on its quad, (0,0) to (1,1): entity models are quads, four vertices each,
// so a line pass can keep just the quad's edges instead of the triangles' diagonals.
out vec2 quadCorner;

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

    int corner = gl_VertexID & 3;
    quadCorner = vec2((corner == 1 || corner == 2) ? 1.0 : 0.0, corner >= 2 ? 1.0 : 0.0);
}
