#version 330
#extension GL_ARB_separate_shader_objects : require

// The Skybox module's Gradient sky: three colour stops from overhead, through the horizon, to below,
// a soft haze where they meet, twinkling stars and slow aurora curtains. Everything is computed from the
// view direction; no textures are read. Colours are mixed in linear light and the stops land exactly on
// the colours picked.

layout(std140) uniform GradientStyle {
    vec4 Top;
    vec4 Horizon;
    vec4 Bottom;
    // x: seconds, y: stars, z: aurora, w: brightness
    vec4 Look;
    // x: speed of the aurora's drift
    vec4 Motion;
};

layout(location = 0) in vec3 skyDirection;

layout(location = 0) out vec4 fragColor;

float hash13(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.zyx + 31.32);
    return fract((p.x + p.y) * p.z);
}

vec3 hash33(vec3 p) {
    p = fract(p * vec3(0.1031, 0.1030, 0.0973));
    p += dot(p, p.yxz + 33.33);
    return fract((p.xxy + p.yxx) * p.zyx);
}

// Gradient noise, roughly -1..1.
float gnoise(vec3 p) {
    vec3 i = floor(p);
    vec3 f = fract(p);
    vec3 u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);

    float n000 = dot(hash33(i) * 2.0 - 1.0, f);
    float n100 = dot(hash33(i + vec3(1.0, 0.0, 0.0)) * 2.0 - 1.0, f - vec3(1.0, 0.0, 0.0));
    float n010 = dot(hash33(i + vec3(0.0, 1.0, 0.0)) * 2.0 - 1.0, f - vec3(0.0, 1.0, 0.0));
    float n110 = dot(hash33(i + vec3(1.0, 1.0, 0.0)) * 2.0 - 1.0, f - vec3(1.0, 1.0, 0.0));
    float n001 = dot(hash33(i + vec3(0.0, 0.0, 1.0)) * 2.0 - 1.0, f - vec3(0.0, 0.0, 1.0));
    float n101 = dot(hash33(i + vec3(1.0, 0.0, 1.0)) * 2.0 - 1.0, f - vec3(1.0, 0.0, 1.0));
    float n011 = dot(hash33(i + vec3(0.0, 1.0, 1.0)) * 2.0 - 1.0, f - vec3(0.0, 1.0, 1.0));
    float n111 = dot(hash33(i + vec3(1.0, 1.0, 1.0)) * 2.0 - 1.0, f - vec3(1.0, 1.0, 1.0));

    float n = mix(
        mix(mix(n000, n100, u.x), mix(n010, n110, u.x), u.y),
        mix(mix(n001, n101, u.x), mix(n011, n111, u.x), u.y),
        u.z);
    return n * 1.6;
}

vec3 toLinear(vec3 c) {
    return pow(max(c, vec3(0.0)), vec3(2.2));
}

void main() {
    vec3 view = normalize(skyDirection);
    float seconds = Look.x;
    float drift = seconds * max(Motion.x, 0.0);
    float y = view.y;
    float pixel = clamp(length(fwidth(view)), 0.00003, 0.01);

    vec3 top = toLinear(Top.rgb);
    vec3 horizon = toLinear(Horizon.rgb);
    vec3 bottom = toLinear(Bottom.rgb);

    vec3 color = y >= 0.0
        ? mix(horizon, top, smoothstep(0.0, 0.75, pow(y, 0.6)))
        : mix(horizon, bottom, smoothstep(0.0, 0.45, pow(-y, 0.7)));

    // A soft haze where the sky meets the ground.
    color += horizon * exp(-abs(y) * 16.0) * 0.3;

    // Aurora: curtains hanging above the horizon. Built from the compass direction alone, so the
    // streaks run straight up and nothing seams where the angle wraps.
    float aurora = Look.z;
    if (aurora > 0.0 && y > 0.0) {
        vec2 compass = normalize(view.xz + vec2(1e-5));
        float sheet = gnoise(vec3(compass * 2.2, drift * 0.035));
        float lift = gnoise(vec3(compass * 1.4 + 7.3, drift * 0.02));
        float streaks = gnoise(vec3(compass * 22.0, drift * 0.06)) * 0.5 + 0.5;
        float base = 0.1 + 0.07 * lift;
        float profile = smoothstep(base, base + 0.035, y) * exp(-max(y - base, 0.0) * 3.2);
        float curtain = pow(clamp(sheet, 0.0, 1.0), 1.4) * mix(0.45, 1.0, streaks) * profile;
        vec3 tint = horizon * 2.4 + vec3(0.02, 0.10, 0.08);
        color += tint * curtain * aurora * 1.6;
    }

    // Stars: at most one per cell of directions, mostly faint pinpricks with a few bright ones, each
    // twinkling at its own pace and fading near the horizon. Starfield sets how many and how bright.
    float stars = Look.y;
    if (stars > 0.0 && y > -0.02) {
        const float CELLS = 64.0;
        vec3 cell = floor(view * CELLS);
        vec3 h = hash33(cell);
        float present = step(1.0 - 0.06 * stars, hash13(cell + 11.0));
        vec3 starDirection = normalize((cell + 0.25 + 0.5 * h) / CELLS);
        float distance = length(view - starDirection);
        float magnitude = pow(hash13(cell + 29.0), 3.0);
        float size = pixel * (0.45 + 0.75 * magnitude);
        float twinkle = 0.6 + 0.4 * sin(seconds * (0.8 + 2.6 * h.y) + h.z * 6.2831853);
        float star = present * exp(-(distance * distance) / (size * size)) * twinkle;
        vec3 starColor = mix(vec3(0.72, 0.84, 1.0), vec3(1.0, 0.93, 0.82), h.z);
        color += starColor * star * (0.35 + 1.4 * magnitude) * (0.5 + 0.5 * stars) * smoothstep(-0.02, 0.22, y);
    }

    color = min(color * Look.w, vec3(1.0));
    color = pow(color, vec3(1.0 / 2.2));

    // Dither against banding in the long, dark gradient.
    color += (hash13(vec3(gl_FragCoord.xy, 3.0)) - 0.5) * (1.5 / 255.0);

    fragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
}
