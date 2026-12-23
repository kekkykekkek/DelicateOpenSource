#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:globals.glsl>

uniform sampler2D Sampler0;

layout(location = 0) in vec4 vertexColor;
layout(location = 1) in vec4 shadedColor;
layout(location = 2) in vec2 texCoord0;
layout(location = 3) in vec3 viewPosition;
layout(location = 4) in vec3 viewNormal;
layout(location = 5) in vec3 worldPosition;

layout(location = 6) flat in ivec2 styleA;
layout(location = 7) flat in ivec2 styleB;
layout(location = 8) in vec2 quadCorner;

layout(location = 0) out vec4 fragColor;

const int BASE_FLAT = 0;
const int BASE_SHADED = 1;
const int BASE_TEXTURED = 2;

const int PATTERN_SCANLINES = 1;
const int PATTERN_GRID = 2;
const int PATTERN_SPARKLE = 3;
const int PATTERN_GLASS = 4;

const float SHINE_PERIOD_BLOCKS = 3.0;

vec3 rgb555(int bits) {
    return vec3(float((bits >> 10) & 31), float((bits >> 5) & 31), float(bits & 31)) / 31.0;
}

vec3 hsv(float h, float s, float v) {
    vec3 k = clamp(abs(fract(vec3(h) + vec3(0.0, 2.0 / 3.0, 1.0 / 3.0)) * 6.0 - 3.0) - 1.0, 0.0, 1.0);
    return v * mix(vec3(1.0), k, s);
}

float hash(vec2 p) {
    return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453);
}

void main() {
    vec4 texel = texture(Sampler0, texCoord0);
    // Keeps the shape of the texture's cut-out parts, such as a skin's outer layer.
    if (texel.a < 0.1) {
        discard;
    }

    // Line pass: only the model's quad edges, a fixed number of pixels wide, in the line colour.
    if (((styleB.y >> 14) & 1) == 1) {
        vec2 perPixel = max(fwidth(quadCorner), vec2(1e-5));
        vec2 edge = min(quadCorner, 1.0 - quadCorner) / perPixel;
        float distance = min(edge.x, edge.y);
        float width = float(((styleB.y >> 12) & 3) + 1);
        float cover = 1.0 - smoothstep(width - 0.5, width + 0.5, distance);
        vec3 lineColor = vertexColor.rgb;
        if (((styleA.y >> 10) & 7) == PATTERN_GLASS) {
            // A lighter tint of the line colour, with a soft halo bleeding inward from the crisp edge.
            float halo = exp(-max(distance - width, 0.0) / (width * 2.5 + 2.0)) * 0.4;
            cover = max(cover, halo);
            lineColor = mix(lineColor, vec3(1.0), 0.35 * (1.0 - smoothstep(width, width * 4.0 + 3.0, distance)));
        }
        if (cover <= 0.003) {
            discard;
        }
        fragColor = vec4(lineColor, vertexColor.a * cover);
        return;
    }

    int flags = styleA.y;
    int base = (flags >> 8) & 3;

    vec4 color = base == BASE_SHADED ? shadedColor : vertexColor;
    if (base == BASE_TEXTURED) {
        color.rgb *= texel.rgb;
    }

    vec3 normal = normalize(viewNormal);
    vec3 toCamera = normalize(-viewPosition);
    float facing = clamp(abs(dot(normal, toCamera)), 0.0, 1.0);

    // GameTime is the day fraction; 1200 turns it into seconds.
    float seconds = GameTime * 1200.0;
    // Camera-block wrap: whole numbers of every period used below (3 in y, 15 in x and z).
    ivec3 wrapped = (CameraBlockPos + ivec3(30000015, 30000003, 30000015)) % ivec3(15, 3, 15);
    vec3 world = worldPosition + vec3(wrapped) - CameraOffset;

    int extra = styleB.y;
    float pulse = 1.0;
    if (((flags >> 13) & 1) == 1) {
        float rate = float(extra & 15) * 0.5;
        pulse = 0.5 + 0.5 * sin(seconds * rate * 6.2831853);
    }

    if (((flags >> 14) & 1) == 1) {
        float rate = float((extra >> 8) & 15) * 0.1;
        float hue = fract(seconds * rate + world.y * 0.2 + (world.x + world.z) * 0.04);
        // Keeps the shading while taking the hue.
        color.rgb = hsv(hue, 0.7, 1.0) * (0.55 + 0.45 * dot(color.rgb, vec3(0.333)));
    }

    float rimStrength = float(flags & 15) / 15.0;
    rimStrength *= mix(0.55, 1.0, pulse);
    if (rimStrength > 0.0) {
        float rimPower = float(((flags >> 4) & 15) + 1);
        float rim = clamp(pow(1.0 - facing, rimPower) * rimStrength, 0.0, 1.0);
        color.rgb = mix(color.rgb, rgb555(styleA.x), rim);
        color.a = max(color.a, rim);
    }

    if (((flags >> 15) & 1) == 1) {
        float coreAlpha = float((extra >> 4) & 15) / 15.0;
        // Solid at the silhouette, thinning toward the middle of whatever faces you.
        color.a *= mix(coreAlpha, 1.0, pow(1.0 - facing, 1.5));
    }
    color.a *= mix(0.82, 1.0, pulse);

    int shine = styleB.x;
    float shineStrength = float(shine & 31) / 31.0;
    if (shineStrength > 0.0) {
        float speed = float((shine >> 5) & 31) * 0.1;
        float width = float(((shine >> 10) & 31) + 1) * 0.02;
        // Slanted and rising, the same size on a model near or far.
        float along = (world.y + 0.4 * (world.x + world.z)) / SHINE_PERIOD_BLOCKS;
        float phase = fract(along - seconds * speed);
        float band = (1.0 - smoothstep(0.0, width, abs(phase - 0.5))) * shineStrength;
        color.rgb += vec3(band);
        color.a = max(color.a, band);
    }

    int pattern = (flags >> 10) & 7;
    if (pattern == PATTERN_SCANLINES) {
        float line = step(0.5, fract(gl_FragCoord.y / 4.0));
        color.a *= mix(0.3, 1.0, line);
    } else if (pattern == PATTERN_GRID) {
        // 0.25-block cells: divides both wrap periods exactly.
        float gy = abs(fract(world.y * 4.0) - 0.5);
        float gd = abs(fract((world.x + world.z) * 4.0) - 0.5);
        float lines = max(smoothstep(0.4, 0.5, gy), smoothstep(0.4, 0.5, gd));
        color.rgb += vec3(lines * 0.45);
        color.a = max(color.a, lines * 0.85);
    } else if (pattern == PATTERN_GLASS) {
        // Clear in the middle of each face, a crisp bright seam on its edges and light bleeding in from them:
        // every part of the model reads as a lit block of glass.
        vec2 fromEdge = min(quadCorner, 1.0 - quadCorner);
        vec2 edgePixels = fromEdge / max(fwidth(quadCorner), vec2(1e-5));
        float pixels = min(edgePixels.x, edgePixels.y);
        float seam = 1.0 - smoothstep(0.6, 1.8, pixels);
        float glow = max(exp(-pixels / 6.0), exp(-min(fromEdge.x, fromEdge.y) * 8.0) * 0.7);
        float sheen = pow(1.0 - facing, 2.0) * 0.3;
        vec3 bright = min(color.rgb * 1.4 + vec3(0.25), vec3(1.0));
        color.rgb = mix(color.rgb, bright, clamp(glow * 0.6 + seam + sheen, 0.0, 1.0));
        color.a = clamp(color.a * (0.4 + glow * 0.9) + seam * 0.8 + sheen * 0.3, 0.0, 1.0);
    } else if (pattern == PATTERN_SPARKLE) {
        vec2 cell = floor(gl_FragCoord.xy / 3.0);
        float tick = floor(seconds * 14.0);
        float spark = step(0.985, hash(cell + vec2(tick, tick * 1.7)));
        color.rgb += vec3(spark);
        color.a = max(color.a, spark);
    }

    fragColor = vec4(min(color.rgb, vec3(1.0)), clamp(color.a, 0.0, 1.0));
}
