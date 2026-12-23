#version 330
#extension GL_ARB_separate_shader_objects : require

// Turns the entity distance field into outline, glow and fill over the scene.
//
// Output is premultiplied: covering colour (outline, fill) raises alpha, glow only adds
// light, so one pass does both under ONE / ONE_MINUS_SRC_ALPHA blending.

uniform sampler2D InSampler;
// Distance from each covered pixel to the silhouette's edge, for the inner glow.
uniform sampler2D InnerSampler;
// Vanilla's enchantment glint texture, for the Glint fill.
uniform sampler2D GlintSampler;

layout(std140) uniform SilhouetteStyle {
    vec4 SecondaryColor;
    vec4 GlintColor;
    vec2 ScreenSize;
    float Time;
    float MaxDistance;
    float OutlineWidth;
    float OutlineAlpha;
    float GlowRadius;
    float GlowStrength;
    float FillAlpha;
    int FillMode;
    int ColorMode;
    float Speed;
    float InnerRadius;
    float InnerStrength;
    float BloomRadius;
    float BloomStrength;
};

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

const int FILL_FLAT = 1;
const int FILL_GRADIENT = 2;
const int FILL_DOTS = 3;
const int FILL_STRIPES = 4;
const int FILL_GLINT = 5;

const int COLOR_RAINBOW = 1;
const int COLOR_WAVE = 2;
const int COLOR_PULSE = 3;

vec3 hue(float h) {
    return clamp(abs(fract(h + vec3(0.0, 2.0 / 3.0, 1.0 / 3.0)) * 6.0 - 3.0) - 1.0, 0.0, 1.0);
}

vec3 shade(vec3 base, vec2 pixel, float time) {
    if (ColorMode == COLOR_RAINBOW) {
        float h = fract((pixel.x + pixel.y) / (ScreenSize.x + ScreenSize.y) * 1.5 - time * 0.15);
        return mix(vec3(1.0), hue(h), 0.85);
    }
    if (ColorMode == COLOR_WAVE) {
        return mix(base, SecondaryColor.rgb, 0.5 + 0.5 * sin((pixel.x + pixel.y) * 0.012 - time * 2.5));
    }
    if (ColorMode == COLOR_PULSE) {
        return mix(base, SecondaryColor.rgb, 0.5 + 0.5 * sin(time * 3.0));
    }
    return base;
}

float fill(vec2 pixel, float time) {
    if (FillMode == FILL_FLAT) {
        return 1.0;
    }
    if (FillMode == FILL_GRADIENT) {
        return mix(0.15, 1.0, 0.5 + 0.5 * sin(pixel.y * 0.035 + time * 2.0));
    }
    if (FillMode == FILL_DOTS) {
        vec2 cell = mod(pixel, 6.0) - 3.0;
        return clamp(1.8 - length(cell), 0.0, 1.0);
    }
    if (FillMode == FILL_GLINT) {
        return 1.0;
    }
    if (FillMode == FILL_STRIPES) {
        float band = mod(pixel.x + pixel.y + time * 12.0, 8.0);
        return clamp(2.5 - abs(band - 4.0), 0.0, 1.0);
    }
    return 0.0;
}

// Two layers of the glint drifting across each other at vanilla's slant, in screen space.
vec3 glint(vec2 pixel, float time) {
    const float c = 0.98481; // cos 10 degrees
    const float s = 0.17365; // sin 10 degrees
    vec2 uv = mat2(c, -s, s, c) * (pixel / 160.0);
    vec3 a = texture(GlintSampler, uv + vec2(-time * 0.11, time * 0.03)).rgb;
    vec3 b = texture(GlintSampler, uv * 0.8 + vec2(time * 0.07, -time * 0.05)).rgb;
    float light = dot(a + b, vec3(0.3333)) * 0.75;
    return GlintColor.rgb * light * GlintColor.a;
}

void main() {
    vec4 field = texture(InSampler, texCoord);
    if (field.a > 0.998) discard;

    vec2 pixel = texCoord * ScreenSize;
    float time = Time * Speed;
    float distance = field.a * MaxDistance;

    float solid = 0.0;
    float glow = 0.0;

    vec3 extra = vec3(0.0);

    if (distance < 0.5) {
        solid = FillAlpha * fill(pixel, time);

        if (InnerRadius > 0.0) {
            vec4 inner = texture(InnerSampler, texCoord);
            float edge = inner.a > 0.998 ? InnerRadius : max(inner.a * MaxDistance - 0.5, 0.0);
            float falloff = clamp(1.0 - edge / InnerRadius, 0.0, 1.0);
            glow = falloff * falloff * InnerStrength;
        }

        if (FillMode == FILL_GLINT) {
            extra = glint(pixel, time);
        }
    } else {
        // Distances run between pixel centres; the silhouette's edge sits half a pixel
        // in from the nearest covered centre.
        float edge = distance - 0.5;

        if (OutlineWidth > 0.0) {
            solid = clamp(OutlineWidth - edge + 0.5, 0.0, 1.0) * OutlineAlpha;
        }

        if (GlowRadius > 0.0) {
            float falloff = clamp(1.0 - max(edge - OutlineWidth, 0.0) / GlowRadius, 0.0, 1.0);
            glow = falloff * falloff * GlowStrength;
        }

        // A soft, wide gaussian halo on top of the glow, for a bloomier look.
        if (BloomStrength > 0.0 && BloomRadius > 0.0) {
            float d = max(edge - OutlineWidth, 0.0);
            float sigma = BloomRadius * 0.5;
            glow += exp(-(d * d) / (2.0 * sigma * sigma)) * BloomStrength;
        }
    }

    if (solid <= 0.0 && glow <= 0.0 && extra == vec3(0.0)) discard;

    vec3 color = shade(field.rgb, pixel, time);
    // The glint only adds light, like vanilla's, so it never darkens what's under it.
    fragColor = vec4(color * min(solid + glow * (1.0 - solid), 1.0) + extra, solid);
}
