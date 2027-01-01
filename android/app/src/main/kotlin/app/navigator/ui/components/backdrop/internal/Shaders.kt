/*
 * Vendored from Kyant0/backdrop v2.0.0 (io.github.kyant0:backdrop), by way of
 * kushagrasinghx/BitChord (GPL-3.0), which carries the changes listed below.
 * https://github.com/Kyant0/backdrop — Copyright 2025 Kyant0, Apache License 2.0
 *
 * Vendored so the library ships as source with this app (binary AARs compiled
 * against older Compose broke at runtime) and to add a backdrop resolution
 * scale for cheaper effect rendering. KMP expect/actual declarations were
 * merged into this single Android source set. Package renamed accordingly.
 */
/*
   Copyright 2025 Kyant

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.
 */

package app.navigator.ui.components.backdrop.internal

import org.intellij.lang.annotations.Language

@Language("AGSL")
private const val RoundedRectSDF = """
float radiusAt(float2 centeredCoord, float4 radii) {
    if (centeredCoord.x >= 0.0) {
        if (centeredCoord.y <= 0.0) return radii.y;
        else return radii.z;
    } else {
        if (centeredCoord.y <= 0.0) return radii.x;
        else return radii.w;
    }
}

float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    float outside = length(max(cornerCoord, 0.0)) - radius;
    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
    return outside + inside;
}

float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
        float2 clamped = max(cornerCoord, 0.0);
        float len = length(clamped);
        return len > 1e-4 ? sign(coord) * (clamped / len) : float2(0.0, 1.0);
    } else {
        float gradX = step(cornerCoord.y, cornerCoord.x);
        return sign(coord) * float2(gradX, 1.0 - gradX);
    }
}"""

@Language("AGSL")
internal const val RoundedRectRefractionShaderString = """
uniform shader content;

uniform float2 size;
uniform float2 offset;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;

$RoundedRectSDF

float circleMap(float x) {
    return 1.0 - sqrt(max(1.0 - x * x, 0.0));
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = (coord + offset) - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);

    float sd = sdRoundedRect(centeredCoord, halfSize, radius);
    if (-sd >= refractionHeight) {
        return content.eval(coord);
    }
    float depth = max(-sd, 0.0);
    float e = clamp(depth / max(refractionHeight, 1.0), 0.0, 1.0);

    // Wide-epsilon central difference removes the medial-axis seam down pills.
    float eps = clamp(refractionHeight * 0.35, 1.0, 10.0);
    float2 g = float2(
        sdRoundedRect(centeredCoord + float2(eps, 0.0), halfSize, radius) -
            sdRoundedRect(centeredCoord - float2(eps, 0.0), halfSize, radius),
        sdRoundedRect(centeredCoord + float2(0.0, eps), halfSize, radius) -
            sdRoundedRect(centeredCoord - float2(0.0, eps), halfSize, radius)
    );
    float gLen = length(g);
    float2 grad = gLen > 1e-4 ? (g / gLen) : float2(0.0, 1.0);
    float axisFade = smoothstep(0.15, 0.85, gLen / (2.0 * eps));
    if (depthEffect > 0.0) {
        float cLen = length(centeredCoord);
        if (cLen > 1e-4) {
            grad = normalize(grad + (depthEffect * 0.35) * (centeredCoord / cLen));
        }
    }

    float bend = circleMap(1.0 - e) * smoothstep(1.0, 0.72, e) * axisFade;
    float d = bend * refractionAmount;
    float2 refractedCoord = coord + d * grad;
    return content.eval(refractedCoord);
}"""

@Language("AGSL")
internal val RoundedRectRefractionWithDispersionShaderString = """
uniform shader content;

uniform float2 size;
uniform float2 offset;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float chromaticAberration;

$RoundedRectSDF

float circleMap(float x) {
    return 1.0 - sqrt(max(1.0 - x * x, 0.0));
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = (coord + offset) - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);

    float sd = sdRoundedRect(centeredCoord, halfSize, radius);
    if (-sd >= refractionHeight) {
        return content.eval(coord);
    }
    float depth = max(-sd, 0.0);
    float e = clamp(depth / max(refractionHeight, 1.0), 0.0, 1.0);

    float eps = clamp(refractionHeight * 0.35, 1.0, 10.0);
    float2 g = float2(
        sdRoundedRect(centeredCoord + float2(eps, 0.0), halfSize, radius) -
            sdRoundedRect(centeredCoord - float2(eps, 0.0), halfSize, radius),
        sdRoundedRect(centeredCoord + float2(0.0, eps), halfSize, radius) -
            sdRoundedRect(centeredCoord - float2(0.0, eps), halfSize, radius)
    );
    float gLen = length(g);
    float2 grad = gLen > 1e-4 ? (g / gLen) : float2(0.0, 1.0);
    float axisFade = smoothstep(0.15, 0.85, gLen / (2.0 * eps));
    if (depthEffect > 0.0) {
        float cLen = length(centeredCoord);
        if (cLen > 1e-4) {
            grad = normalize(grad + (depthEffect * 0.35) * (centeredCoord / cLen));
        }
    }

    float bend = circleMap(1.0 - e) * smoothstep(1.0, 0.72, e) * axisFade;
    float d = bend * refractionAmount;
    float2 refractedCoord = coord + d * grad;

    // Crisp 3-channel optical prism split concentrated along the outer bevel.
    float rimSplit = (1.0 - e) * (1.0 - e);
    float2 disp = grad * (d * chromaticAberration * 0.10 * rimSplit);

    half4 gCol = content.eval(refractedCoord);
    half4 rCol = content.eval(refractedCoord + disp);
    half4 bCol = content.eval(refractedCoord - disp);
    return half4(rCol.r, gCol.g, bCol.b, gCol.a);
}"""

@Language("AGSL")
internal const val LiquidGlassToneShaderString = """
uniform shader content;

uniform float2 size;
uniform float2 offset;
uniform float4 cornerRadii;
uniform float3 tintRgb;
uniform float tintAlpha;
uniform float isDark;
uniform float adaptive;

$RoundedRectSDF

float hashDither(float2 p) {
    float3 p3 = fract(float3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z) - 0.5;
}

half4 main(float2 coord) {
    half4 src = content.eval(coord);
    float a = float(src.a);
    float3 c = a > 1e-4 ? clamp(float3(src.rgb) / a, 0.0, 1.0) : float3(0.0);
    float l = dot(c, float3(0.2126, 0.7152, 0.0722));

    float2 halfSize = size * 0.5;
    float2 centeredCoord = (coord + offset) - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);
    float sd = sdRoundedRect(centeredCoord, halfSize, radius);
    float depth = max(-sd, 0.0);

    float3 outColor;
    if (isDark > 0.5) {
        // Luma-preserving tone compression keeps vivid poster hues rich instead of
        // desaturating them, while holding WCAG contrast even over pure white.
        float lOut = l / (1.0 + l * (0.72 * adaptive));
        float lScale = l > 1e-4 ? (lOut / l) : 1.0;
        float3 mapped = c * lScale;
        float satBoost = mix(1.28, 1.16, clamp(l, 0.0, 1.0));
        mapped = clamp(float3(lOut) + (mapped - float3(lOut)) * satBoost, 0.0, 1.0);

        // Over pure black, lift smoothly to iOS 27's charcoal glass floor (~54/255).
        float darkLift = 0.165 * adaptive * (1.0 - smoothstep(0.0, 0.42, l));
        outColor = mapped * (1.0 - tintAlpha) + tintRgb * tintAlpha + float3(darkLift);

        // Delicate top catchlight and soft inner edge depth.
        float topFactor = clamp(-centeredCoord.y / max(halfSize.y, 1.0), 0.0, 1.0);
        float bevel = smoothstep(max(min(halfSize.x, halfSize.y) * 0.45, 4.0), 0.0, depth);
        outColor += float3(0.032 * topFactor * bevel * adaptive);
        outColor -= float3(0.022 * (1.0 - topFactor) * bevel * adaptive);
    } else {
        float satBoost = mix(1.14, 1.04, clamp(l, 0.0, 1.0));
        c = clamp(float3(l) + (c - float3(l)) * satBoost, 0.0, 1.0);

        outColor = c * (1.0 - tintAlpha) + tintRgb * tintAlpha;

        float topFactor = clamp(-centeredCoord.y / max(halfSize.y, 1.0), 0.0, 1.0);
        float bevel = smoothstep(max(min(halfSize.x, halfSize.y) * 0.45, 4.0), 0.0, depth);
        outColor += float3(0.035 * topFactor * bevel * adaptive);
        outColor -= float3(0.02 * (1.0 - topFactor) * bevel * adaptive);
    }

    // Break 8-bit gradient banding across dark blurs.
    outColor += float3(hashDither(coord) * (0.8 / 255.0));
    outColor = clamp(outColor, 0.0, 1.0);
    return half4(half3(outColor * a), src.a);
}"""

@Language("AGSL")
internal const val DefaultHighlightShaderString = """
uniform float2 size;
uniform float4 cornerRadii;
layout(color) uniform half4 color;
uniform float angle;
uniform float falloff;

$RoundedRectSDF

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = coord - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);

    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
    float2 normal = float2(cos(angle), sin(angle));
    float dDiag = abs(dot(grad, normal));
    float dVert = abs(grad.y);
    float lobe = max(pow(dDiag, falloff), pow(dVert, falloff * 1.15) * 0.78);
    // Keep a faint continuous ambient glass rim so opposite corners never disappear.
    float intensity = mix(0.20, 1.0, lobe);
    return color * intensity;
}"""

@Language("AGSL")
internal const val AmbientHighlightShaderString = """
uniform float2 size;
uniform float4 cornerRadii;
uniform float angle;
uniform float falloff;

$RoundedRectSDF

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = coord - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);

    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
    float2 normal = float2(cos(angle), sin(angle));
    float d = dot(grad, normal);
    float intensity = pow(abs(d), falloff);
    float t = step(0.0, d);
    return half4(t, t, t, 1.0) * intensity;
}"""
