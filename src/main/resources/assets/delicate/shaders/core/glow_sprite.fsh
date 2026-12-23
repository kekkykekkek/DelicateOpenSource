#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>

layout(location = 0) in vec4 vertexColor;

// -1..1 across the sprite in both directions.
layout(location = 1) in vec2 sprite;

layout(location = 0) out vec4 fragColor;

void main() {
    float r2 = dot(sprite, sprite);
    if (r2 > 1.0) {
        discard;
    }

    // A soft round body of light with a small white-hot core, so a flat quad reads as a glowing mote.
    float body = exp(-r2 * 4.5) * (1.0 - r2);
    float core = exp(-r2 * 45.0);

    vec3 color = mix(vertexColor.rgb, vec3(1.0), core * 0.75);
    float alpha = vertexColor.a * clamp(body + core * 0.8, 0.0, 1.0);
    if (alpha < 0.004) {
        discard;
    }

    fragColor = vec4(color, alpha) * ColorModulator;
}
