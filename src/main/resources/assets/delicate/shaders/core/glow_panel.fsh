#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>

layout(location = 0) in vec4 vertexColor;

// x: distance from the lit edge in blocks, positive inside the shape.
// y: how far the light spreads; negative for soft light with no line and no fill.
layout(location = 1) in vec2 field;

layout(location = 0) out vec4 fragColor;

const float FILL = 0.1;

void main() {
#ifdef CUBE
    // -1..1 across one face of a glass cube: lit along its four edges.
    float d = 1.0 - max(abs(field.x), abs(field.y));
    float spread = 0.3;
    bool lined = true;
#else
    float d = field.x;
    float spread = max(abs(field.y), 1e-4);
    bool lined = field.y > 0.0;
#endif
    float halo = exp(-abs(d) / spread);

    vec3 color = vertexColor.rgb;
    float light = halo * (lined ? 0.6 : 0.9);
    if (lined) {
        // A line about a pixel and a half wide at any distance, anti-aliased against the pixel grid.
        float pixel = max(fwidth(d), 1e-5);
        float line = 1.0 - smoothstep(0.35 * pixel, 1.1 * pixel, abs(d));
        light += line + (d > 0.0 ? FILL : 0.0);
        color = mix(color, vec3(1.0), line * 0.4 + halo * 0.12);
    }

    float alpha = vertexColor.a * clamp(light, 0.0, 1.0);
    if (alpha < 0.003) {
        discard;
    }
    fragColor = vec4(color, alpha) * ColorModulator;
}
