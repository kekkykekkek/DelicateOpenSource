#version 330

// The uniform blocks are inlined rather than pulled in with #include, matching
// what vanilla's gui.vsh does: it keeps the pipeline independent of include
// resolution, which is one less thing to go wrong for a shader owned by a mod.
// Field order follows 1.21.11's dynamictransforms.glsl (it differs from 26.3's).
layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
    mat4 TextureMat;
};
layout(std140) uniform Projection {
    mat4 ProjMat;
};

in vec3 Position;
in vec2 UV0;
in vec4 Color;
in vec3 Normal;

out vec4 vertexColor;
out vec2 arcCoord;
out float innerRatio;
out float softness;
out float strokePx;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);

    vertexColor = Color;
    // Position within the corner, in units of the corner radius: 0 at the arc
    // centre, 1 on the arc itself.
    arcCoord = UV0;
    // Carried per-vertex (identical on all four) rather than as uniforms, because
    // the GUI renderer batches every quad sharing a pipeline into one draw call.
    // Normal is three signed bytes, so each is a fraction in steps of 1/127.
    innerRatio = Normal.x;
    softness = Normal.y;
    // A ring this many screen pixels wide, whatever the radius; sent divided by 16.
    strokePx = Normal.z * 16.0;
}
