#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:globals.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>

// Vanilla's screen-space lines, one pixel wider so the fragment shader can feather the edges.

#ifdef FADE
layout(std140) uniform EspFade {
    // x: squared distance past which nothing shows (0 for no limit), y: share of it where fading starts, z: 1 to fade
    vec4 Fade;
};
#endif

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec3 Normal;
layout(location = 3) in float LineWidth;

layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;
layout(location = 2) out vec4 vertexColor;
// Signed distance from the line's middle, in pixels, and half the line's own width.
layout(location = 3) out float edge;
layout(location = 4) out float halfWidth;

const float VIEW_SHRINK = 1.0 - (1.0 / 256.0);
const mat4 VIEW_SCALE = mat4(
    VIEW_SHRINK, 0.0, 0.0, 0.0,
    0.0, VIEW_SHRINK, 0.0, 0.0,
    0.0, 0.0, VIEW_SHRINK, 0.0,
    0.0, 0.0, 0.0, 1.0
);

void main() {
    vec4 linePosStart = ProjMat * VIEW_SCALE * ModelViewMat * vec4(Position, 1.0);
    vec4 linePosEnd = ProjMat * VIEW_SCALE * ModelViewMat * vec4(Position + Normal, 1.0);

    vec3 ndc1 = linePosStart.xyz / linePosStart.w;
    vec3 ndc2 = linePosEnd.xyz / linePosEnd.w;

    vec2 lineScreenDirection = normalize((ndc2.xy - ndc1.xy) * ScreenSize);
    float padded = LineWidth + 2.0;
    vec2 lineOffset = vec2(-lineScreenDirection.y, lineScreenDirection.x) * padded / ScreenSize;

    if (lineOffset.x < 0.0) {
        lineOffset *= -1.0;
    }

    float side = gl_VertexIndex % 2 == 0 ? 1.0 : -1.0;
    gl_Position = vec4((ndc1 + vec3(lineOffset * side, 0.0)) * linePosStart.w, linePosStart.w);
    edge = side * padded * 0.5;
    halfWidth = LineWidth * 0.5;

    sphericalVertexDistance = fog_spherical_distance(Position + ModelOffset);
    cylindricalVertexDistance = fog_cylindrical_distance(Position + ModelOffset);
    vertexColor = Color;

#ifdef FADE
    if (Fade.x > 0.0) {
        vec3 view = (ModelViewMat * vec4(Position, 1.0)).xyz;
        float fraction = dot(view, view) / Fade.x;
        if (fraction >= 1.0) {
            vertexColor.a = 0.0;
        } else if (Fade.z > 0.5 && fraction > Fade.y) {
            vertexColor.a *= clamp((1.0 - fraction) / max(1.0 - Fade.y, 1e-4), 0.0, 1.0);
        }
    }
#endif
}
