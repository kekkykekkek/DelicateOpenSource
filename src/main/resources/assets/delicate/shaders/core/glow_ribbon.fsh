#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>

layout(location = 0) in vec4 vertexColor;

// x: how white-hot the centre line is, 0..1. y: 0 on one edge, 1 on the other.
layout(location = 1) in vec2 ribbon;

layout(location = 0) out vec4 fragColor;

void main() {
    float across = abs(ribbon.y * 2.0 - 1.0);

    // A rounded body fading to nothing at the edges, so the flat quad reads as a soft
    // tube of light rather than a strip of paper.
    float body = 1.0 - across * across;
    body *= body;

    float core = pow(max(1.0 - across * 3.0, 0.0), 2.0) * ribbon.x;

    vec3 color = mix(vertexColor.rgb, vec3(1.0), core);
    float alpha = vertexColor.a * clamp(body + core, 0.0, 1.0);
    if (alpha < 0.004) {
        discard;
    }

    fragColor = vec4(color, alpha) * ColorModulator;
}
