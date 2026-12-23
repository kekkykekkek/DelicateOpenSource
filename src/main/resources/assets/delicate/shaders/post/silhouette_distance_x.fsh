#version 330
#extension GL_ARB_separate_shader_objects : require

// Pass 1 of a separable Euclidean distance transform over the entity mask, limited to
// Radius pixels.
//
// For each pixel, finds the nearest covered pixel in the same row. Alpha stores that
// horizontal distance as n / 255, which an 8-bit target holds exactly; 1.0 means
// nothing within Radius. RGB carries the covering entity's colour along.
//
// With Invert set, covered and uncovered swap: each covered pixel finds its distance to the
// silhouette's edge from the inside, for the inner glow.

uniform sampler2D InSampler;

layout(std140) uniform DistanceConfig {
    vec2 TexelSize;
    float Radius;
    float MaxDistance;
    int Invert;
};

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

void main() {
    bool invert = Invert != 0;
    vec4 center = texture(InSampler, texCoord);
    if ((center.a > 0.5) != invert) {
        fragColor = vec4(center.rgb, 0.0);
        return;
    }

    int radius = int(Radius);
    for (int i = 1; i <= radius; i++) {
        vec2 offset = vec2(TexelSize.x * float(i), 0.0);

        vec4 right = texture(InSampler, texCoord + offset);
        if ((right.a > 0.5) != invert) {
            fragColor = vec4(right.rgb, float(i) / 255.0);
            return;
        }

        vec4 left = texture(InSampler, texCoord - offset);
        if ((left.a > 0.5) != invert) {
            fragColor = vec4(left.rgb, float(i) / 255.0);
            return;
        }
    }

    fragColor = vec4(0.0, 0.0, 0.0, 1.0);
}
