#version 330

// Visible Only: keeps a masked pixel only where an entity was drawn in front of the world.
//
// TerrainDepth is the level's depth after opaque terrain, before entities; SceneDepth is the
// finished frame's. Where an entity is in sight it made the depth nearer (1.21.11 depth: smaller).
// Where the two are still equal, the world hid whatever the mask has there.

uniform sampler2D MaskSampler;
uniform sampler2D TerrainDepthSampler;
uniform sampler2D SceneDepthSampler;

in vec2 texCoord;

out vec4 fragColor;

void main() {
    vec4 mask = texture(MaskSampler, texCoord);
    if (mask.a <= 0.5) {
        fragColor = vec4(0.0);
        return;
    }

    float terrain = texture(TerrainDepthSampler, texCoord).r;
    float scene = texture(SceneDepthSampler, texCoord).r;
    fragColor = scene < terrain ? mask : vec4(0.0);
}
