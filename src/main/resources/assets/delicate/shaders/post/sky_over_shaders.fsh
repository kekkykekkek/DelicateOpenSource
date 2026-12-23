#version 330

// Skybox Over Shaders: lays Delicate's sky over a shader pack's frame, only where nothing was
// drawn (the depth is still at the far plane, 1.0 on 1.21.11).

uniform sampler2D SkySampler;
uniform sampler2D DepthSampler;

in vec2 texCoord;

out vec4 fragColor;

void main() {
    if (texelFetch(DepthSampler, ivec2(gl_FragCoord.xy), 0).r < 1.0) {
        discard;
    }
    fragColor = vec4(texture(SkySampler, texCoord).rgb, 1.0);
}
