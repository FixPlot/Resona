package com.aidj.app

object VisualizerShaders {
    const val VERTEX_SHADER = """#version 300 es
precision highp float;
layout(location = 0) in vec2 aPos;
out vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

    const val BLIT_FRAGMENT_SHADER = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uTex;
void main() {
    vec3 c = texture(uTex, vUv).rgb;
    fragColor = vec4(c, 1.0);
}
"""

    const val SHADERTOY_COMPAT_HEADER = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;
#define texture2D texture
#define iGlobalTime iTime

uniform vec3 iResolution;
uniform float iTime;
uniform float iTimeDelta;
uniform int iFrame;
uniform sampler2D iChannel0;
uniform sampler2D iChannel1;
uniform float uBass;
uniform float uMid;
uniform float uTreble;
uniform float uEnergy;
uniform float uBeat;
uniform vec3 uAccent;
uniform vec3 uSecondary;
uniform float uSensitivity;
uniform float uSpeed;
uniform float uBrightness;
uniform float uFeedback;
"""

    private const val BUILTIN_HEADER = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;

uniform vec3 iResolution;
uniform float iTime;
uniform float iTimeDelta;
uniform int iFrame;
uniform sampler2D iChannel0;
uniform sampler2D iChannel1;
uniform float uBass;
uniform float uMid;
uniform float uTreble;
uniform float uEnergy;
uniform float uBeat;
uniform vec3 uAccent;
uniform vec3 uSecondary;
uniform float uSensitivity;
uniform float uSpeed;
uniform float uBrightness;
uniform float uFeedback;

float fft(float x) {
    return texture(iChannel0, vec2(clamp(x, 0.01, 0.99), 0.25)).r;
}

float wave(float x) {
    return (texture(iChannel0, vec2(clamp(x, 0.01, 0.99), 0.75)).r - 0.5) * 2.0;
}

mat2 rot2(float a) {
    float c = cos(a);
    float s = sin(a);
    return mat2(c, -s, s, c);
}

vec3 synthPal(float t) {
    vec3 a = mix(uAccent, uSecondary, 0.5 + 0.5 * sin(t * 6.28318));
    vec3 hi = vec3(1.0, 0.95, 0.98);
    vec3 shift = 0.5 + 0.5 * cos(6.28318 * (t + vec3(0.0, 0.33, 0.67)));
    return mix(a, mix(shift, hi, 0.25), 0.32);
}

vec2 aspectUv(vec2 uv) {
    vec2 p = uv * 2.0 - 1.0;
    p.x *= iResolution.x / max(iResolution.y, 1.0);
    return p;
}
"""

    val builtInPresets: List<VisualizerPreset> = listOf(
        VisualizerPreset(
            id = "prism_lasers",
            name = "Prism Lasers",
            category = VisualizerCategory.TRAILS,
            builtInKey = "prism_lasers",
            usesFeedback = true,
            defaultSensitivity = 1.25f,
            defaultSpeed = 1.0f,
            defaultFeedback = 0.91f,
            defaultBrightness = 1.05f
        ),
        VisualizerPreset(
            id = "hyper_tunnel",
            name = "Hyper Tunnel",
            category = VisualizerCategory.SPACE_3D,
            builtInKey = "hyper_tunnel",
            usesFeedback = true,
            defaultSensitivity = 1.20f,
            defaultSpeed = 1.05f,
            defaultFeedback = 0.84f,
            defaultBrightness = 1.05f
        ),
        VisualizerPreset(
            id = "nebula_ribbon",
            name = "Nebula Ribbon",
            category = VisualizerCategory.TRAILS,
            builtInKey = "nebula_ribbon",
            usesFeedback = true,
            defaultSensitivity = 1.20f,
            defaultSpeed = 0.95f,
            defaultFeedback = 0.90f,
            defaultBrightness = 1.05f
        ),
        VisualizerPreset(
            id = "solar_halo",
            name = "Solar Halo",
            category = VisualizerCategory.SPECTRUM,
            builtInKey = "solar_halo",
            usesFeedback = true,
            defaultSensitivity = 1.25f,
            defaultSpeed = 1.0f,
            defaultFeedback = 0.82f,
            defaultBrightness = 1.05f
        ),
        VisualizerPreset(
            id = "liquid_plasma",
            name = "Liquid Plasma",
            category = VisualizerCategory.TRAILS,
            builtInKey = "liquid_plasma",
            usesFeedback = false,
            defaultSensitivity = 1.15f,
            defaultSpeed = 0.90f,
            defaultFeedback = 0.65f,
            defaultBrightness = 1.0f
        ),
        VisualizerPreset(
            id = "cyber_horizon",
            name = "Cyber Horizon",
            category = VisualizerCategory.SPACE_3D,
            builtInKey = "cyber_horizon",
            usesFeedback = true,
            defaultSensitivity = 1.20f,
            defaultSpeed = 1.05f,
            defaultFeedback = 0.72f,
            defaultBrightness = 1.05f
        ),
        VisualizerPreset(
            id = "kaleido_flux",
            name = "Kaleido Flux",
            category = VisualizerCategory.TRAILS,
            builtInKey = "kaleido_flux",
            usesFeedback = true,
            defaultSensitivity = 1.25f,
            defaultSpeed = 1.0f,
            defaultFeedback = 0.89f,
            defaultBrightness = 1.05f
        ),
        VisualizerPreset(
            id = "vortex_rings",
            name = "Vortex Rings",
            category = VisualizerCategory.SPACE_3D,
            builtInKey = "vortex_rings",
            usesFeedback = true,
            defaultSensitivity = 1.25f,
            defaultSpeed = 1.0f,
            defaultFeedback = 0.88f,
            defaultBrightness = 1.05f
        ),
        VisualizerPreset(
            id = "dual_scope",
            name = "Dual Scope",
            category = VisualizerCategory.SPECTRUM,
            builtInKey = "dual_scope",
            usesFeedback = true,
            defaultSensitivity = 1.30f,
            defaultSpeed = 1.0f,
            defaultFeedback = 0.88f,
            defaultBrightness = 1.10f
        ),
        VisualizerPreset(
            id = "silk_bars",
            name = "Silk Bars",
            category = VisualizerCategory.SPECTRUM,
            builtInKey = "silk_bars",
            usesFeedback = true,
            defaultSensitivity = 1.20f,
            defaultSpeed = 1.0f,
            defaultFeedback = 0.70f,
            defaultBrightness = 1.05f
        )
    )

    private val builtInBodies: Map<String, String> = mapOf(
        "prism_lasers" to """
void main() {
    float t = iTime * uSpeed;
    vec2 uv = vUv;
    vec2 d = uv - 0.5;
    float zoom = 0.986 - 0.016 * clamp(uBass + uBeat * 0.5, 0.0, 1.5);
    float twist = 0.012 * sin(t * 0.42) + 0.014 * uMid;
    vec2 fbUv = rot2(twist) * (d * zoom) + 0.5;
    vec3 prev = texture(iChannel1, clamp(fbUv, 0.002, 0.998)).rgb;
    vec3 prevR = texture(iChannel1, clamp(fbUv + d * 0.006, 0.002, 0.998)).rgb;
    vec3 prevB = texture(iChannel1, clamp(fbUv - d * 0.006, 0.002, 0.998)).rgb;
    vec3 trail = vec3(prevR.r, prev.g, prevB.b) * clamp(uFeedback, 0.0, 0.96);

    vec2 p = aspectUv(uv);
    vec3 col = vec3(0.0);

    for (int i = 0; i < 4; i++) {
        float fi = float(i);
        float ang = t * (0.35 + fi * 0.14) + fi * 1.57079;
        vec2 q = rot2(ang) * p;
        float xNorm = clamp(q.x * 0.42 + 0.5, 0.02, 0.98);
        float w = wave(xNorm) * (0.28 + 0.24 * uBass);
        float f = fft(fract(xNorm * 0.8 + fi * 0.17));
        float curve = w + 0.14 * sin(q.x * 4.5 + t * 2.1 + fi * 2.0) * (0.4 + f);
        float dist = abs(q.y - curve);
        float width = 0.006 + 0.009 * f + 0.006 * uBeat;
        float beam = width / (dist + 0.004);
        beam = pow(clamp(beam * 0.22, 0.0, 2.5), 1.55);
        vec3 c = synthPal(fi * 0.23 + t * 0.09 + xNorm * 0.35);
        col += c * beam * (0.42 + 0.75 * uEnergy);
    }

    float r = length(p);
    float a = atan(p.y, p.x);
    float ringSpec = fft(abs(a) / 3.14159);
    float ringR = 0.26 + 0.18 * uBass + 0.14 * ringSpec;
    float ring = 0.007 / (abs(r - ringR) + 0.005);
    col += synthPal(t * 0.12 + ringSpec * 0.4) * pow(clamp(ring * 0.35, 0.0, 2.0), 1.6) * (0.45 + 0.7 * uBeat);

    vec3 outCol = max(trail * 0.985, col) + col * 0.22;
    outCol *= uBrightness;
    outCol = outCol / (1.0 + outCol * 0.28);
    fragColor = vec4(clamp(outCol, 0.0, 1.0), 1.0);
}
""",
        "hyper_tunnel" to """
void main() {
    float t = iTime * uSpeed;
    vec2 p = aspectUv(vUv);
    vec2 drift = vec2(sin(t * 0.55) * 0.14, cos(t * 0.43) * 0.11);
    vec2 q = p + drift;
    float r = max(length(q), 0.035);
    float a = atan(q.y, q.x);

    float z = 0.65 / r + t * (1.2 + uBass * 1.4);
    float ang = a / 6.28318 + 0.14 * sin(z * 0.5 + t * 0.5);
    float sp = fft(abs(sin(a * 3.0)) * 0.85 + 0.05);
    float wv = wave(fract(a / 6.28318 + 0.5));

    float gridZ = abs(fract(z * 1.25) - 0.5);
    float gridA = abs(fract(ang * 12.0 + wv * 0.25) - 0.5);
    float ringLine = smoothstep(0.08 + sp * 0.06, 0.0, gridZ);
    float spokeLine = smoothstep(0.06, 0.0, gridA);

    float coreGlow = exp(-r * (2.6 - uBeat * 0.8)) * (0.45 + 0.9 * uBass);
    vec3 col = vec3(0.0);
    col += synthPal(z * 0.08 + t * 0.06) * ringLine * (0.45 + 1.2 * sp);
    col += synthPal(ang * 2.0 + t * 0.10 + 0.35) * spokeLine * (0.28 + 0.9 * uMid);
    col += mix(uAccent, vec3(1.0), 0.35) * coreGlow;
    col *= smoothstep(0.04, 0.32, r);

    vec2 fbUv = (vUv - 0.5) * (0.985 - 0.01 * uBass) + 0.5;
    vec3 prev = texture(iChannel1, clamp(fbUv, 0.002, 0.998)).rgb * clamp(uFeedback * 0.92, 0.0, 0.92);
    vec3 outCol = max(prev, col) + col * 0.35;
    outCol *= uBrightness;
    outCol = outCol / (1.0 + outCol * 0.25);
    fragColor = vec4(clamp(outCol, 0.0, 1.0), 1.0);
}
""",
        "nebula_ribbon" to """
void main() {
    float t = iTime * uSpeed;
    vec2 d = vUv - 0.5;
    vec2 fbUv = rot2(0.008 * sin(t * 0.35)) * (d * 0.992) + 0.5 + vec2(0.0, 0.0025);
    vec3 prev = texture(iChannel1, clamp(fbUv, 0.002, 0.998)).rgb * clamp(uFeedback, 0.0, 0.95);

    vec2 p = aspectUv(vUv);
    vec3 col = vec3(0.0);
    for (int i = 0; i < 5; i++) {
        float fi = float(i);
        float u = clamp(vUv.x, 0.02, 0.98);
        float f = fft(fract(u * 0.75 + fi * 0.14));
        float w = wave(u);
        float yOff = (fi - 2.0) * 0.18;
        float sway = 0.24 * sin(p.x * (1.8 + fi * 0.45) + t * (0.9 + fi * 0.18) + fi) * (0.45 + uMid);
        float ribbonY = yOff + sway + w * (0.22 + 0.18 * uBass) + (f - 0.25) * 0.22;
        float dist = abs(p.y - ribbonY);
        float glow = (0.010 + 0.014 * f) / (dist + 0.006);
        vec3 c = synthPal(fi * 0.19 + u * 0.45 + t * 0.07);
        col += c * pow(clamp(glow * 0.25, 0.0, 2.2), 1.65) * (0.45 + 0.65 * uEnergy);
    }

    vec3 bg = mix(uSecondary, uAccent, vUv.y) * (0.05 + 0.08 * uBass);
    vec3 outCol = max(prev * 0.98, col + bg);
    outCol *= uBrightness;
    outCol = outCol / (1.0 + outCol * 0.26);
    fragColor = vec4(clamp(outCol, 0.0, 1.0), 1.0);
}
""",
        "solar_halo" to """
void main() {
    float t = iTime * uSpeed;
    vec2 p = aspectUv(vUv);
    float r = length(p);
    float a = atan(p.y, p.x);
    float aNorm = abs(a) / 3.1415926;

    float sp = fft(aNorm * 0.92 + 0.03);
    float sp2 = fft(fract(aNorm * 0.5 + 0.25));
    float wv = wave(aNorm);

    float baseR = 0.30 + 0.07 * uBass + 0.05 * uBeat;
    float outerR = baseR + sp * 0.36 + wv * 0.05;
    float innerR = baseR * 0.86;

    float rays = smoothstep(outerR + 0.025, outerR - 0.015, r) * smoothstep(innerR - 0.02, innerR + 0.02, r);
    float seg = 0.55 + 0.45 * cos(a * 36.0 + t * 1.4);
    float rim = 0.010 / (abs(r - outerR) + 0.006);
    float innerRim = 0.009 / (abs(r - baseR) + 0.006);
    float core = exp(-r * 5.2) * (0.35 + 0.95 * uBass);

    vec3 c1 = synthPal(aNorm * 0.8 + t * 0.08);
    vec3 c2 = mix(uAccent, uSecondary, sp2);
    vec3 col = c1 * rays * seg * (0.55 + 0.9 * sp);
    col += mix(c1, vec3(1.0), 0.35) * pow(clamp(rim * 0.32, 0.0, 2.0), 1.5);
    col += c2 * pow(clamp(innerRim * 0.28, 0.0, 1.8), 1.6) * (0.5 + 0.8 * uMid);
    col += uAccent * core;

    vec2 fbUv = (vUv - 0.5) * (0.986 - 0.01 * uBeat) + 0.5;
    vec3 prev = texture(iChannel1, clamp(fbUv, 0.002, 0.998)).rgb * clamp(uFeedback * 0.86, 0.0, 0.88);
    vec3 outCol = max(prev, col) + col * 0.24;
    outCol *= uBrightness;
    outCol = outCol / (1.0 + outCol * 0.24);
    fragColor = vec4(clamp(outCol, 0.0, 1.0), 1.0);
}
""",
        "liquid_plasma" to """
void main() {
    float t = iTime * uSpeed * 0.65;
    vec2 p = aspectUv(vUv) * 1.45;
    float b = uBass;
    float m = uMid;

    vec2 q = p;
    for (int i = 0; i < 4; i++) {
        float fi = float(i) + 1.0;
        q += vec2(
            sin(q.y * (1.4 + fi * 0.4) + t * (0.9 + fi * 0.2) + b * 2.0),
            cos(q.x * (1.3 + fi * 0.4) - t * (0.8 + fi * 0.25) + m * 2.2)
        ) * (0.32 / fi);
    }

    float f1 = fft(clamp(abs(sin(q.x * 0.7)), 0.03, 0.95));
    float f2 = fft(clamp(abs(cos(q.y * 0.7)), 0.03, 0.95));
    float v = 0.5 + 0.5 * sin(q.x * 1.9 + q.y * 1.6 + t);
    float ridge = pow(1.0 - abs(sin(q.x * 2.1 - q.y * 1.8)), 4.0);

    vec3 col = mix(uSecondary * 0.45, uAccent, v);
    col = mix(col, synthPal(v * 0.8 + t * 0.12), 0.55);
    col *= (0.38 + 0.75 * f1 + 0.45 * uEnergy);
    col += mix(uAccent, vec3(1.0), 0.45) * ridge * (0.28 + 0.85 * f2 + 0.5 * uBeat);

    vec3 prev = texture(iChannel1, vUv).rgb * clamp(uFeedback * 0.65, 0.0, 0.72);
    vec3 outCol = mix(col, max(col, prev), 0.45) * uBrightness;
    outCol = outCol / (1.0 + outCol * 0.22);
    fragColor = vec4(clamp(outCol, 0.0, 1.0), 1.0);
}
""",
        "cyber_horizon" to """
void main() {
    float t = iTime * uSpeed;
    vec2 uv = vUv;
    vec2 p = aspectUv(uv);
    float horizon = -0.04;
    vec3 col = vec3(0.0);

    if (p.y > horizon) {
        float skyH = clamp((p.y - horizon) / 1.1, 0.0, 1.0);
        col += mix(uSecondary * 0.48, vec3(0.02, 0.02, 0.07), pow(skyH, 0.65));

        vec2 sunPos = vec2(0.0, horizon + 0.34);
        float sunD = length(p - sunPos);
        float sunR = 0.27 + 0.05 * uBass + 0.03 * uBeat;
        float sunMask = smoothstep(sunR, sunR - 0.012, sunD);
        float stripes = smoothstep(-0.1, 0.25, sin((p.y - horizon) * 42.0 - t * 2.2));
        float cutBand = mix(1.0, stripes, smoothstep(sunPos.y + 0.04, horizon + 0.06, p.y));
        vec3 sunCol = mix(uSecondary, uAccent, clamp((p.y - horizon) * 1.8, 0.0, 1.0));
        col += sunCol * sunMask * cutBand * 1.15;
        col += sunCol * exp(-sunD * 3.8) * (0.35 + 0.55 * uBass);

        float specX = abs(uv.x - 0.5) * 1.85;
        float ridgeH = horizon + 0.05 + fft(clamp(specX, 0.02, 0.98)) * 0.42;
        float mtn = smoothstep(ridgeH + 0.015, ridgeH - 0.005, p.y);
        float mtnEdge = 0.008 / (abs(p.y - ridgeH) + 0.006);
        col = mix(col, vec3(0.03, 0.03, 0.08), mtn * 0.90);
        col += mix(uAccent, vec3(1.0), 0.3) * clamp(mtnEdge * 0.35, 0.0, 1.5);
    } else {
        float depth = max(horizon - p.y, 0.015);
        float gz = 0.28 / depth + t * (1.8 + uBass * 1.2);
        float gx = p.x / (depth * 1.7);
        float lineX = smoothstep(0.07, 0.0, abs(fract(gx) - 0.5));
        float lineZ = smoothstep(0.08, 0.0, abs(fract(gz) - 0.5));
        float grid = max(lineX, lineZ);
        float sp = fft(clamp(abs(uv.x - 0.5) * 1.8, 0.02, 0.96));
        float fade = smoothstep(0.015, 0.32, depth);
        col += mix(uSecondary * 0.14, vec3(0.02, 0.01, 0.05), fade);
        col += synthPal(gz * 0.06 + abs(gx) * 0.05) * grid * (0.45 + 1.1 * sp + 0.4 * uBeat) * (1.15 - fade * 0.55);
    }

    float hGlow = exp(-abs(p.y - horizon) * 14.0) * (0.45 + 0.7 * uBass);
    col += mix(uAccent, uSecondary, 0.5) * hGlow;

    vec3 prev = texture(iChannel1, vUv).rgb * clamp(uFeedback * 0.65, 0.0, 0.72);
    vec3 outCol = max(prev, col) * uBrightness;
    outCol = outCol / (1.0 + outCol * 0.24);
    fragColor = vec4(clamp(outCol, 0.0, 1.0), 1.0);
}
""",
        "kaleido_flux" to """
void main() {
    float t = iTime * uSpeed;
    vec2 d = vUv - 0.5;
    vec2 fbUv = rot2(0.016 * (0.4 + uMid)) * (d * (0.985 - 0.012 * uBass)) + 0.5;
    vec3 prev = texture(iChannel1, clamp(fbUv, 0.002, 0.998)).rgb * clamp(uFeedback, 0.0, 0.95);

    vec2 p = aspectUv(vUv);
    p = rot2(t * 0.22) * p;
    float r = length(p);
    float a = atan(p.y, p.x);
    float seg = 6.2831853 / 6.0;
    a = mod(a, seg);
    a = abs(a - seg * 0.5);
    vec2 kp = vec2(cos(a), sin(a)) * r;

    vec3 col = vec3(0.0);
    for (int i = 0; i < 3; i++) {
        float fi = float(i);
        vec2 q = rot2(t * (0.4 + fi * 0.25) + uBass) * kp;
        float f = fft(clamp(r * 0.65 + fi * 0.22, 0.02, 0.96));
        float w = wave(clamp(fract(q.x * 0.7 + 0.5), 0.02, 0.98));
        float d1 = abs(sin(q.x * 5.0 + t + w * 2.0) * cos(q.y * 5.0 - t * 0.8));
        float glow = (0.045 + 0.05 * f) / (d1 + 0.03);
        col += synthPal(r * 0.6 + fi * 0.28 + t * 0.08) * pow(clamp(glow * 0.25, 0.0, 2.0), 1.75) * (0.45 + 0.85 * f);
    }

    vec3 outCol = max(prev * 0.985, col) + col * 0.20;
    outCol *= uBrightness;
    outCol = outCol / (1.0 + outCol * 0.26);
    fragColor = vec4(clamp(outCol, 0.0, 1.0), 1.0);
}
""",
        "vortex_rings" to """
void main() {
    float t = iTime * uSpeed;
    vec2 d = vUv - 0.5;
    float distCenter = length(d);
    vec2 fbUv = rot2(0.022 * (0.5 + distCenter) * (0.6 + uMid)) * (d * (0.984 - 0.014 * uBeat)) + 0.5;
    vec3 prev = texture(iChannel1, clamp(fbUv, 0.002, 0.998)).rgb * clamp(uFeedback, 0.0, 0.95);

    vec2 p = aspectUv(vUv);
    float r = length(p);
    float a = atan(p.y, p.x);
    vec3 col = vec3(0.0);

    for (int i = 0; i < 4; i++) {
        float fi = float(i);
        float phase = fract(t * 0.34 + fi * 0.25);
        float targetR = phase * 1.25;
        float sp = fft(clamp(0.08 + fi * 0.20 + abs(sin(a * 2.0)) * 0.15, 0.02, 0.96));
        float wobble = 0.05 * sin(a * (4.0 + fi * 2.0) + t * 2.0) * (0.4 + sp);
        float ringDist = abs(r - (targetR + wobble));
        float intensity = (0.008 + 0.012 * sp + 0.008 * uBeat) / (ringDist + 0.005);
        float fade = smoothstep(0.0, 0.12, phase) * (1.0 - smoothstep(0.75, 1.0, phase));
        col += synthPal(phase * 0.7 + fi * 0.2 + t * 0.06) * pow(clamp(intensity * 0.30, 0.0, 2.2), 1.6) * fade;
    }

    vec3 outCol = max(prev * 0.985, col) + col * 0.24;
    outCol *= uBrightness;
    outCol = outCol / (1.0 + outCol * 0.26);
    fragColor = vec4(clamp(outCol, 0.0, 1.0), 1.0);
}
""",
        "dual_scope" to """
void main() {
    float t = iTime * uSpeed;
    vec2 d = vUv - 0.5;
    vec2 fbUv = d * 0.994 + 0.5;
    vec3 prev = texture(iChannel1, clamp(fbUv, 0.002, 0.998)).rgb * clamp(uFeedback, 0.0, 0.94);

    vec2 p = aspectUv(vUv);
    float u = clamp(vUv.x, 0.02, 0.98);
    float w1 = wave(u) * (0.48 + 0.34 * uBass);
    float w2 = wave(clamp(1.0 - u, 0.02, 0.98)) * (0.36 + 0.30 * uMid);
    float f = fft(u);

    float d1 = abs(p.y - (w1 + 0.06 * sin(p.x * 3.0 + t * 2.0)));
    float d2 = abs(p.y - (w2 - 0.06 * cos(p.x * 2.6 - t * 1.7)));

    float b1 = (0.007 + 0.006 * uBeat) / (d1 + 0.004);
    float b2 = (0.006 + 0.005 * f) / (d2 + 0.004);

    vec3 col = uAccent * pow(clamp(b1 * 0.35, 0.0, 2.4), 1.65);
    col += uSecondary * pow(clamp(b2 * 0.32, 0.0, 2.2), 1.65);
    col += vec3(1.0) * smoothstep(0.014, 0.0, min(d1, d2)) * 0.55;

    float grid = smoothstep(0.012, 0.0, abs(p.y)) * 0.14;
    col += uAccent * grid;

    vec3 outCol = max(prev * 0.97, col) + col * 0.25;
    outCol *= uBrightness;
    outCol = outCol / (1.0 + outCol * 0.25);
    fragColor = vec4(clamp(outCol, 0.0, 1.0), 1.0);
}
""",
        "silk_bars" to """
void main() {
    float t = iTime * uSpeed;
    vec2 uv = vUv;
    float bands = 40.0;
    float bx = uv.x * bands;
    float cell = floor(bx);
    float localX = fract(bx);
    float freqU = clamp((cell + 0.5) / bands, 0.02, 0.98);
    float sp = fft(freqU);

    float barMask = smoothstep(0.14, 0.24, localX) * smoothstep(0.86, 0.76, localX);
    float yMir = abs(uv.y - 0.5) * 2.0;
    float barH = 0.04 + sp * 0.84;
    float body = smoothstep(barH + 0.02, barH - 0.015, yMir) * barMask;
    float cap = smoothstep(0.024, 0.0, abs(yMir - (barH + 0.025))) * barMask;
    float halo = exp(-max(yMir - barH, 0.0) * 9.0) * barMask * sp * 0.55;

    vec3 barCol = synthPal(freqU * 0.75 + t * 0.05);
    vec3 col = barCol * body * (0.65 + 0.65 * (1.0 - yMir));
    col += mix(barCol, vec3(1.0), 0.5) * cap * 1.1;
    col += barCol * halo;
    col += mix(uSecondary, uAccent, uv.x) * (0.04 + 0.08 * uBass) * exp(-yMir * 3.0);

    vec3 prev = texture(iChannel1, uv).rgb * clamp(uFeedback * 0.72, 0.0, 0.78);
    vec3 outCol = max(prev, col) * uBrightness;
    outCol = outCol / (1.0 + outCol * 0.22);
    fragColor = vec4(clamp(outCol, 0.0, 1.0), 1.0);
}
"""
    )

    fun isBuiltInKey(key: String): Boolean = builtInBodies.containsKey(key)

    fun fragmentSourceFor(preset: VisualizerPreset): String {
        if (preset.customGlsl.isNotBlank()) {
            return VisualizerCodec.wrapCustomGlsl(preset.customGlsl)
        }
        val body = builtInBodies[preset.builtInKey] ?: builtInBodies.getValue("prism_lasers")
        return BUILTIN_HEADER + body
    }
}
