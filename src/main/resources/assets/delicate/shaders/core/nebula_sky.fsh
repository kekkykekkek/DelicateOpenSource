#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform NebulaStyle {
    vec4 Look;
    vec4 Tint;
    vec4 Background;
    vec4 Style;
};

uniform sampler2D SkyImage;

layout(location = 0) in vec3 skyDirection;

layout(location = 0) out vec4 fragColor;

const float PI = 3.14159265;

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
    return 1.6 * mix(
        mix(mix(n000, n100, u.x), mix(n010, n110, u.x), u.y),
        mix(mix(n001, n101, u.x), mix(n011, n111, u.x), u.y),
        u.z);
}

const mat3 OCTAVE_TURN = mat3(0.00, 0.80, 0.60, -0.80, 0.36, -0.48, -0.60, -0.48, 0.64);

float fbm(vec3 p) {
    float sum = 0.0;
    float amplitude = 0.5;
    for (int i = 0; i < 5; i++) {
        sum += gnoise(p) * amplitude;
        p = OCTAVE_TURN * p * 2.02;
        amplitude *= 0.5;
    }
    return sum * 0.5 + 0.5;
}

float ridged(vec3 p) {
    float sum = 0.0;
    float amplitude = 0.5;
    for (int i = 0; i < 5; i++) {
        float crest = 1.0 - abs(gnoise(p));
        sum += crest * crest * amplitude;
        p = OCTAVE_TURN * p * 2.03;
        amplitude *= 0.5;
    }
    return sum;
}

float cells(vec3 p) {
    vec3 i = floor(p);
    vec3 f = fract(p);
    float nearest = 1.0;
    for (int x = -1; x <= 1; x++) {
        for (int y = -1; y <= 1; y++) {
            for (int z = -1; z <= 1; z++) {
                vec3 o = vec3(float(x), float(y), float(z));
                nearest = min(nearest, length(o + hash33(i + o) - f));
            }
        }
    }
    return nearest;
}

vec3 rotateY(vec3 v, float a) {
    float c = cos(a);
    float s = sin(a);
    return vec3(c * v.x + s * v.z, v.y, -s * v.x + c * v.z);
}

float gas(vec3 p, int pattern, float t, float warp) {
    vec3 q = vec3(fbm(p + vec3(0.0, t * 0.1, 0.0)), fbm(p + vec3(5.2, 1.3, t * 0.07)), fbm(p + vec3(1.7, 9.2, 0.0)));
    p += (q - 0.5) * (1.6 + warp);

    if (pattern == 1) {
        return smoothstep(0.25, 0.9, fbm(p * 0.8)) * 0.7 + pow(ridged(p * 1.2), 3.0) * 0.6;
    } else if (pattern == 2) {
        float petals = 1.0 - smoothstep(0.0, 0.7, cells(p * 1.4));
        return petals * smoothstep(0.3, 0.8, fbm(p * 0.6)) * 1.2;
    } else if (pattern == 3) {
        return pow(ridged(p * vec3(0.6, 2.2, 0.6)), 4.0) * 1.3;
    } else if (pattern == 4) {
        float flame = fbm(p * vec3(1.0, 0.45, 1.0) - vec3(0.0, t * 0.4, 0.0));
        return pow(smoothstep(0.35, 0.95, flame), 1.5) * 1.3;
    } else if (pattern == 5) {
        float angle = atan(p.z, p.x);
        float arm = sin(angle * 2.0 + length(p.xz) * 1.5 - p.y * 0.5) * 0.5 + 0.5;
        return smoothstep(0.3, 1.0, arm * fbm(p)) * 1.6 + pow(fbm(p * 2.0), 3.0) * 0.4;
    } else if (pattern == 6) {
        float bands = sin(p.y * 4.0 + fbm(p) * 6.0) * 0.5 + 0.5;
        return pow(ridged(p), 3.0) * (0.4 + bands);
    } else if (pattern == 7) {
        float edge = cells(p * 1.8);
        return (smoothstep(0.35, 0.05, edge) * 0.6 + pow(ridged(p * 1.5), 2.5) * 0.5) * smoothstep(0.25, 0.7, fbm(p * 0.5));
    } else if (pattern == 8) {
        float body = fbm(p * 0.7);
        return smoothstep(0.55, 0.62, body) * (1.0 - smoothstep(0.62, 0.8, body)) * 2.0 + smoothstep(0.7, 1.0, body) * 0.15;
    }
    return pow(smoothstep(0.3, 0.95, fbm(p)), 1.4) * 1.3;
}

vec3 stars(vec3 view, float seconds, float strength) {
    vec3 grid = view * 180.0;
    vec3 cell = floor(grid);
    vec3 spark = hash33(cell);
    float present = step(0.965, hash13(cell + 11.0));
    float dist = length(fract(grid) - spark);
    float twinkle = 0.6 + 0.4 * sin(seconds * (1.0 + spark.x * 3.0) + spark.y * 40.0);
    float point = present * smoothstep(0.18, 0.0, dist) * twinkle;
    vec3 tint = mix(vec3(0.7, 0.8, 1.0), vec3(1.0, 0.85, 0.7), spark.z);
    return tint * point * strength * 2.0;
}

vec3 picture(vec3 view, float scale, float mode) {
    vec2 uv;
    if (mode > 1.5) {
        uv = vec2(atan(view.x, -view.z) / (2.0 * PI) + 0.5, acos(clamp(view.y, -1.0, 1.0)) / PI);
        uv.x *= max(floor(scale + 0.5), 1.0);
    } else {
        vec3 a = abs(view);
        if (a.y >= a.x && a.y >= a.z) {
            uv = view.xz / a.y;
        } else if (a.x >= a.z) {
            uv = vec2(view.z * sign(view.x), -view.y) / a.x;
        } else {
            uv = vec2(-view.x * sign(view.z), -view.y) / a.z;
        }
        uv = uv * 0.5 * scale + 0.5;
    }
    return pow(texture(SkyImage, uv).rgb, vec3(2.2));
}

void main() {
    vec3 view = normalize(skyDirection);
    float seconds = Look.x;
    float scale = max(Look.y, 0.05);
    float brightness = Look.z;
    float mode = Look.w;
    int animation = int(Style.x + 0.5);
    int pattern = int(Style.y + 0.5);
    float t = animation == 0 ? 0.0 : seconds * Background.w;

    vec3 color;
    if (mode > 0.5) {
        color = picture(view, scale, mode) * brightness;
    } else {
        vec3 dir = view;
        float warp = 0.0;
        float pulse = 1.0;
        if (animation == 2) dir = rotateY(dir, t * 0.15);
        if (animation == 3) pulse = 0.75 + 0.35 * sin(t * 2.0);
        if (animation == 4) warp = 1.2 + 0.8 * sin(t * 0.7);
        vec3 p = dir * 2.2 * scale;
        if (animation == 1 || animation == 3) p += vec3(t * 0.12, 0.0, t * 0.05);
        if (animation == 4) p += vec3(sin(t * 0.3), cos(t * 0.23), sin(t * 0.17)) * 0.8;

        float density = clamp(gas(p, pattern, t, warp), 0.0, 2.0);
        vec3 deep = Tint.rgb * vec3(0.55, 0.35, 0.9) + vec3(0.1, 0.0, 0.15);
        vec3 shade = mix(deep, Tint.rgb, smoothstep(0.2, 1.0, fbm(p * 1.7 + 3.1)));
        vec3 hot = mix(Tint.rgb, vec3(1.0), 0.6);

        color = Background.rgb;
        color += stars(view, seconds, Tint.w) * (1.0 - smoothstep(0.1, 0.8, density));
        color += shade * density * 1.4 * pulse;
        color += hot * pow(max(density - 0.8, 0.0), 2.0) * 1.5 * pulse;
        color *= brightness;
    }

    color = vec3(1.0) - exp(-max(color, vec3(0.0)) * 1.4);
    color = pow(color, vec3(1.0 / 2.2));

    color += (hash13(vec3(gl_FragCoord.xy, 7.0)) - 0.5) * (1.5 / 255.0);

    fragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
}
