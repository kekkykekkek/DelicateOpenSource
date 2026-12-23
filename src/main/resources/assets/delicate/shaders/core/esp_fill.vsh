#version 330

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>

#ifdef FADE
layout(std140) uniform EspFade {
    // x: squared distance past which nothing shows (0 for no limit), y: share of it where fading starts, z: 1 to fade
    vec4 Fade;
};
#endif

in vec3 Position;
in vec4 Color;

out vec4 vertexColor;

void main() {
    vec4 view = ModelViewMat * vec4(Position, 1.0);
    gl_Position = ProjMat * view;
    vertexColor = Color;

#ifdef FADE
    if (Fade.x > 0.0) {
        float fraction = dot(view.xyz, view.xyz) / Fade.x;
        if (fraction >= 1.0) {
            vertexColor.a = 0.0;
        } else if (Fade.z > 0.5 && fraction > Fade.y) {
            vertexColor.a *= clamp((1.0 - fraction) / max(1.0 - Fade.y, 1e-4), 0.0, 1.0);
        }
    }
#endif
}
