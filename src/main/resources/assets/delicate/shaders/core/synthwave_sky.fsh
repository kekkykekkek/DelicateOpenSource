#version 330
#extension GL_ARB_separate_shader_objects : require

// The Skybox module's Synthwave sky: a striped neon sun sinking behind wireframe mountains,
// a hot pink horizon, and a glowing grid racing toward you below. Everything is computed
// from the view direction; no textures are read.
//
// Lighting is done in linear colour and tone-mapped once at the end. Edges are sized against
// the angle one pixel covers, so they stay crisp at any resolution.

layout(std140) uniform SynthwaveStyle {
    // x: seconds, y: sun strength, z: brightness, w: horizon glow
    vec4 Look;
    // x: speed of the grid and the sun's bars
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

const mat3 OCTAVE_TURN = mat3(0.00, 0.80, 0.60, -0.80, 0.36, -0.48, -0.60, -0.48, 0.64);

// Ridged fractal noise, 0..1: sharp crests, for the mountain peaks. [pixel] is one pixel's
// size in the units of [p]; octaves finer than that fade out.
float ridged(vec3 p, int octaves, float pixel) {
    float sum = 0.0;
    float weight = 0.0;
    float amplitude = 0.5;
    float frequency = 1.0;
    for (int i = 0; i < octaves; i++) {
        float visible = clamp(1.5 - frequency * pixel * 2.0, 0.0, 1.0);
        float crest = 1.0 - abs(gnoise(p));
        sum += crest * crest * amplitude * visible;
        weight += amplitude * visible;
        p = OCTAVE_TURN * p * 2.03;
        frequency *= 2.03;
        amplitude *= 0.5;
    }
    return weight > 0.0 ? sum / weight : 0.0;
}

void main() {
    vec3 view = normalize(skyDirection);
    float seconds = Look.x;
    float strength = Look.y;
    float brightness = Look.z;
    float horizonGlow = Look.w;
    float speed = max(Motion.x, 0.0);

    float pixel = clamp(length(fwidth(view)), 0.00003, 0.01);
    float y = view.y;

    // Hot pink at the horizon, through purple, to near black overhead.
    vec3 color = mix(vec3(1.0, 0.07, 0.30), vec3(0.12, 0.004, 0.22), smoothstep(0.0, 0.22, y));
    color = mix(color, vec3(0.004, 0.0005, 0.02), smoothstep(0.18, 0.75, y));

    // The sun, in flat coordinates around its centre, so its bars are straight.
    vec3 sun = normalize(vec3(0.0, 0.17, -1.0));
    float facing = dot(view, sun);
    if (facing > 0.0) {
        vec3 right = normalize(cross(sun, vec3(0.0, 1.0, 0.0)));
        vec3 up = cross(right, sun);
        vec2 sp = vec2(dot(view, right), dot(view, up)) / facing;
        float radius = 0.27;
        float dist = length(sp);
        float edge = pixel * 1.5;
        float inside = smoothstep(radius + edge, radius - edge, dist);

        // 0 at the bottom, 1 at the top; bars cut the lower half, thinning as they rise.
        float v = clamp((sp.y + radius) / (2.0 * radius), 0.0, 1.0);
        float bars = fract(v * 12.0 - seconds * 0.12 * speed);
        float gap = clamp((0.55 - v) * 1.25, 0.0, 1.0);
        float barEdge = max(fwidth(v * 12.0), 0.001);
        float keep = v > 0.55 ? 1.0 : smoothstep(gap - barEdge, gap + barEdge, bars);

        vec3 sunColor = mix(vec3(1.0, 0.02, 0.35), vec3(1.0, 0.75, 0.08), smoothstep(0.0, 1.0, v));
        color = mix(color, sunColor * 2.2, inside * keep * min(strength, 1.0));
        color += vec3(1.0, 0.1, 0.45) * exp(-max(dist - radius, 0.0) * 7.0) * 0.4 * strength;
    }

    // Mountains along the horizon: ridged peaks around the full circle, dark shapes with a
    // neon outline and contour lines.
    float azimuth = atan(view.x, view.z);
    vec3 around = vec3(cos(azimuth) * 2.5, sin(azimuth) * 2.5, 4.0);
    float peaks = ridged(around, 5, pixel * 2.5);
    float ridgeLine = 0.012 + 0.11 * pow(peaks, 2.2);
    if (y > -0.005 && y < ridgeLine + pixel * 6.0) {
        float body = smoothstep(ridgeLine + pixel, ridgeLine - pixel, y) * step(-0.005, y);
        float outline = exp(-abs(y - ridgeLine) / (pixel * 1.2));
        float contours = 1.0 - smoothstep(0.0, pixel * 1.4, abs(fract(y * 60.0) - 0.5) / 60.0);
        vec3 mountain = vec3(0.012, 0.0, 0.03) + vec3(0.05, 0.6, 1.0) * contours * 0.25 * body;
        color = mix(color, mountain, body);
        color += vec3(0.1, 0.8, 1.0) * outline * 0.9;
    }

    // Neon horizon line and its haze.
    color += vec3(1.0, 0.15, 0.7) * (exp(-abs(y) / max(pixel * 1.5, 0.0006)) * 1.5 + exp(-abs(y) * 40.0) * 0.25) * horizonGlow;

    if (y < 0.0) {
        vec2 g = view.xz / max(-y, 0.002);
        g.y += seconds * 2.5 * speed;
        vec2 width = max(fwidth(g), vec2(0.0001));
        vec2 toLine = abs(fract(g * 0.5) - 0.5) * 2.0;
        vec2 lineCore = 1.0 - smoothstep(vec2(0.0), width * 1.2, toLine);
        vec2 lineGlow = exp(-toLine / (width * 6.0 + 0.04));
        float line = max(lineCore.x, lineCore.y) + max(lineGlow.x, lineGlow.y) * 0.25;
        // Lines closer together than a pixel near the horizon only alias, so they fade there.
        line *= smoothstep(0.0, -0.05, y) * (1.0 - clamp(max(width.x, width.y) * 0.8, 0.0, 1.0));
        vec3 ground = vec3(0.006, 0.0, 0.016) + vec3(1.0, 0.06, 0.7) * line * 1.4;
        ground += vec3(1.0, 0.1, 0.5) * exp(y * 25.0) * 0.12;
        color = mix(color, ground, smoothstep(0.0, -0.01, y));
    }

    // Filmic shoulder in linear light, then to the display's gamma.
    color = vec3(1.0) - exp(-max(color, vec3(0.0)) * brightness * 0.8);
    color = pow(color, vec3(1.0 / 2.2));

    // Dither against banding in the dark gradients.
    color += (hash13(vec3(gl_FragCoord.xy, 7.0)) - 0.5) * (1.5 / 255.0);

    fragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
}
