#version 330
#extension GL_ARB_separate_shader_objects : require

// The uniform blocks are inlined rather than pulled in with #include, matching
// what vanilla's gui.vsh does: it keeps the pipeline independent of include
// resolution, which is one less thing to go wrong for a shader owned by a mod.
// Field order follows 26.3's dynamictransforms.glsl.
layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};
layout(std140) uniform Projection {
    mat4 ProjMat;
};

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Color;
layout(location = 3) in vec3 Normal;

layout(location = 0) out vec4 vertexColor;
layout(location = 1) out vec2 arcCoord;
layout(location = 2) out float innerRatio;
layout(location = 3) out float softness;
layout(location = 4) out float strokePx;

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
