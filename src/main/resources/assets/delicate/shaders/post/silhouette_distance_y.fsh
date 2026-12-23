#version 330
#extension GL_ARB_separate_shader_objects : require

// Pass 2 of the distance transform: the squared distance to the nearest covered pixel
// is the smallest rowDistance(y + dy)^2 + dy^2 over the column window, which is exact.
//
// Alpha stores distance / MaxDistance (1.0 = nothing in range), so the resolution is
// finest for the thin outlines that need it most.

uniform sampler2D InSampler;

layout(std140) uniform DistanceConfig {
    vec2 TexelSize;
    float Radius;
    float MaxDistance;
    int Invert;
};

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

float rowDistance(float alpha) {
    return alpha > 0.998 ? 1.0e4 : floor(alpha * 255.0 + 0.5);
}

void main() {
    vec4 center = texture(InSampler, texCoord);
    float row = rowDistance(center.a);
    if (row == 0.0) {
        fragColor = vec4(center.rgb, 0.0);
        return;
    }

    float best = row * row;
    vec3 color = center.rgb;

    int radius = int(Radius);
    for (int j = 1; j <= radius; j++) {
        float dy2 = float(j * j);
        // Rows further out can only add distance.
        if (dy2 >= best) break;

        vec2 offset = vec2(0.0, TexelSize.y * float(j));

        vec4 up = texture(InSampler, texCoord + offset);
        float upRow = rowDistance(up.a);
        float upDistance = upRow * upRow + dy2;
        if (upDistance < best) {
            best = upDistance;
            color = up.rgb;
        }

        vec4 down = texture(InSampler, texCoord - offset);
        float downRow = rowDistance(down.a);
        float downDistance = downRow * downRow + dy2;
        if (downDistance < best) {
            best = downDistance;
            color = down.rgb;
        }
    }

    float distance = sqrt(best);
    fragColor = vec4(color, distance >= MaxDistance ? 1.0 : distance / MaxDistance);
}
