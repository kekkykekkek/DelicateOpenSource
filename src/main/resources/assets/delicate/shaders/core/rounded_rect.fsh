#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};

layout(location = 0) in vec4 vertexColor;
layout(location = 1) in vec2 arcCoord;
layout(location = 2) in float innerRatio;
layout(location = 3) in float softness;
layout(location = 4) in float strokePx;

layout(location = 0) out vec4 fragColor;

void main() {
    float dist = length(arcCoord);

    // fwidth is the change in dist across one *screen* pixel, so the edge is always
    // one real pixel wide no matter the GUI scale. That is the whole point of doing
    // this on the GPU: the scanline fallback can only ever resolve the edge to one
    // GUI pixel, which is a 2x2 or 3x3 block on screen.
    float px = max(fwidth(dist), 1.0e-5);

    float coverage;
    if (softness > 0.0) {
        // A shadow or glow: solid inside, then a smooth fall to nothing over the
        // last `softness` of the radius.
        float t = clamp((1.0 - dist) / softness, 0.0, 1.0);
        coverage = t * t * (3.0 - 2.0 * t);
    } else {
        coverage = clamp(0.5 - (dist - 1.0) / px, 0.0, 1.0);
        if (strokePx > 0.0) {
            // An outline a fixed number of screen pixels wide, however large the corner.
            coverage -= clamp(0.5 - (dist - (1.0 - strokePx * px)) / px, 0.0, 1.0);
        } else if (innerRatio > 0.0) {
            // Ring rather than disc: subtract the inner arc's coverage. Valid as a plain
            // subtraction because innerRatio < 1, so the inner coverage never exceeds it.
            coverage -= clamp(0.5 - (dist - innerRatio) / px, 0.0, 1.0);
        }
    }
    if (coverage <= 0.0) {
        discard;
    }

    vec4 color = vertexColor;
    color.a *= coverage;
    if (color.a == 0.0) {
        discard;
    }
    fragColor = color * ColorModulator;
}
