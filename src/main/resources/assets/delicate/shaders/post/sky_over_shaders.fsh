#version 330
#extension GL_ARB_separate_shader_objects : require

// Skybox Over Shaders: lays Delicate's sky over a shader pack's frame, only where nothing was
// drawn (the depth is still at the far plane, 0 in 26.x's reversed order).

uniform sampler2D SkySampler;
uniform sampler2D DepthSampler;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

void main() {
    if (texelFetch(DepthSampler, ivec2(gl_FragCoord.xy), 0).r > 0.0) {
        discard;
    }
    fragColor = vec4(texture(SkySampler, texCoord).rgb, 1.0);
}
