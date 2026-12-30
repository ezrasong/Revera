/*
 * Vendored from Kyant0/backdrop v2.0.0 (io.github.kyant0:backdrop)
 * https://github.com/Kyant0/backdrop — Copyright 2025 Kyant0, Apache License 2.0
 *
 * Vendored so the library ships as source with this app (binary AARs compiled
 * against older Compose broke at runtime) and to add a backdrop resolution
 * scale for cheaper effect rendering. KMP expect/actual declarations were
 * merged into this single Android source set. Package renamed accordingly.
 * Myspoti copy taken from BitChord's vendored tree (github.com/kushagrasinghx/BitChord,
 * app/src/main/java/com/music/bitchord/ui/components/backdrop at edc1e6f), which adds
 * backdropScale and exportedBackdrop to drawBackdrop. Package renamed again for Myspoti.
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

package com.music.spotui.ui.immersive.shell.backdrop.internal

import org.intellij.lang.annotations.Language

@Language("AGSL")
private const val RoundedRectGradSDF = """
float radiusAt(float2 coord, float4 radii) {
    float2 r = (coord.x >= 0.0) ? radii.yz : radii.xw;
    return (coord.y <= 0.0) ? r.x : r.y;
}

float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    if (cornerCoord.x > 0.0 || cornerCoord.y > 0.0) {
        float2 v = max(cornerCoord, 0.0);
        return sign(coord) * (v * inversesqrt(max(dot(v, v), 1e-12)));
    } else {
        float gradX = step(cornerCoord.y, cornerCoord.x);
        return sign(coord) * float2(gradX, 1.0 - gradX);
    }
}"""

@Language("AGSL")
private const val RoundedRectSDF = """
$RoundedRectGradSDF

float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    float outside = length(max(cornerCoord, 0.0)) - radius;
    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
    return outside + inside;
}"""

@Language("AGSL")
private const val ApplyColorControls = """
half4 applyColorControls(half4 c) {
    if (hasColorControls > 0.5) {
        half luma = dot(c.rgb, half3(0.213, 0.715, 0.072));
        c.rgb = clamp(mix(half3(luma), c.rgb, half(colorSaturation)) + half(colorBrightness) * c.a, half3(0.0), half3(c.a));
    }
    return c;
}"""

@Language("AGSL")
internal const val RoundedRectRefractionShaderString = """
uniform shader content;

uniform float2 halfSize;
uniform float minHalfSize;
uniform float2 coordShift;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float invRefractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float hasColorControls;
uniform float colorSaturation;
uniform float colorBrightness;
uniform float blurRadius;

$RoundedRectSDF

$ApplyColorControls

half4 sampleBackdrop(float2 p) {
    if (blurRadius <= 0.0) {
        return content.eval(p);
    }
    float2 d = float2(blurRadius, blurRadius);
    half4 c = content.eval(p) * 0.28;
    c += content.eval(p + float2(-d.x, -d.y)) * 0.18;
    c += content.eval(p + float2( d.x, -d.y)) * 0.18;
    c += content.eval(p + float2(-d.x,  d.y)) * 0.18;
    c += content.eval(p + float2( d.x,  d.y)) * 0.18;
    return c;
}

float circleMap(float x) {
    return 1.0 - sqrt(max(0.0, 1.0 - x * x));
}

half4 main(float2 coord) {
    float2 centeredCoord = coord + coordShift;
    float radius = radiusAt(centeredCoord, cornerRadii);

    float sd = sdRoundedRect(centeredCoord, halfSize, radius);
    if (-sd >= refractionHeight) {
        return applyColorControls(sampleBackdrop(coord));
    }
    sd = min(sd, 0.0);

    float d = circleMap(1.0 + sd * invRefractionHeight) * refractionAmount;
    float gradRadius = min(radius * 1.5, minHalfSize);
    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
    if (depthEffect != 0.0) {
        float cLen2 = dot(centeredCoord, centeredCoord);
        if (cLen2 > 1e-6) {
            float2 normal = grad + depthEffect * centeredCoord * inversesqrt(cLen2);
            grad = normal * inversesqrt(max(dot(normal, normal), 1e-12));
        }
    }

    float2 refractedCoord = coord + d * grad;
    return applyColorControls(sampleBackdrop(refractedCoord));
}"""

@Language("AGSL")
internal const val RoundedRectRefractionWithDispersionShaderString = """
uniform shader content;

uniform float2 halfSize;
uniform float minHalfSize;
uniform float2 coordShift;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float invRefractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float dispersionScale;
uniform float hasColorControls;
uniform float colorSaturation;
uniform float colorBrightness;
uniform float blurRadius;

$RoundedRectSDF

$ApplyColorControls

half4 sampleBackdrop(float2 p) {
    if (blurRadius <= 0.0) {
        return content.eval(p);
    }
    float2 d = float2(blurRadius, blurRadius);
    half4 c = content.eval(p) * 0.28;
    c += content.eval(p + float2(-d.x, -d.y)) * 0.18;
    c += content.eval(p + float2( d.x, -d.y)) * 0.18;
    c += content.eval(p + float2(-d.x,  d.y)) * 0.18;
    c += content.eval(p + float2( d.x,  d.y)) * 0.18;
    return c;
}

float circleMap(float x) {
    return 1.0 - sqrt(max(0.0, 1.0 - x * x));
}

half4 main(float2 coord) {
    float2 centeredCoord = coord + coordShift;
    float radius = radiusAt(centeredCoord, cornerRadii);

    float sd = sdRoundedRect(centeredCoord, halfSize, radius);
    if (-sd >= refractionHeight) {
        return applyColorControls(sampleBackdrop(coord));
    }
    sd = min(sd, 0.0);

    float d = circleMap(1.0 + sd * invRefractionHeight) * refractionAmount;
    float gradRadius = min(radius * 1.5, minHalfSize);
    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
    if (depthEffect != 0.0) {
        float cLen2 = dot(centeredCoord, centeredCoord);
        if (cLen2 > 1e-6) {
            float2 normal = grad + depthEffect * centeredCoord * inversesqrt(cLen2);
            grad = normal * inversesqrt(max(dot(normal, normal), 1e-12));
        }
    }

    float2 refractedDelta = d * grad;
    float2 refractedCoord = coord + refractedDelta;
    float dispersionIntensity = (centeredCoord.x * centeredCoord.y) * dispersionScale;
    float2 dispersedCoord = refractedDelta * (dispersionIntensity * 0.45);
    float dispLen2 = dot(dispersedCoord, dispersedCoord);

    if (dispLen2 < 1e-4) {
        return applyColorControls(sampleBackdrop(refractedCoord));
    }

    // Bound maximum channel separation so corners never explode into harsh rainbow fringes.
    const float MAX_DISP = 6.0;
    if (dispLen2 > MAX_DISP * MAX_DISP) {
        dispersedCoord *= MAX_DISP * inversesqrt(dispLen2);
    }

    // When inline blur is active, every dispersed channel MUST read the blurred backdrop,
    // never raw sharp pixels (mixing blurred green with sharp red/blue causes ghost fringes).
    if (blurRadius > 0.0) {
        half4 base = sampleBackdrop(refractedCoord);
        half4 redS = sampleBackdrop(refractedCoord + dispersedCoord);
        half4 blueS = sampleBackdrop(refractedCoord - dispersedCoord);
        half a = (redS.a + base.a + blueS.a) * half(1.0 / 3.0);
        half4 color = half4(redS.r, base.g, blueS.b, a);
        color.rgb = clamp(color.rgb, half3(0.0), half3(color.a));
        return applyColorControls(color);
    }

    // Smooth 7-band spectral dispersion over the already Gaussian-blurred backdrop
    // (mirrors liquid-glass-studio's multipass blur -> Snell-style refraction -> dispersion).
    float2 step1 = dispersedCoord * (1.0 / 3.0);
    float2 step2 = dispersedCoord * (2.0 / 3.0);

    const half INV_3_5 = 2.0 / 7.0;
    const half INV_7 = 1.0 / 7.0;
    const half INV_3 = 1.0 / 3.0;

    half4 red = content.eval(refractedCoord + dispersedCoord);
    half4 orange = content.eval(refractedCoord + step2);
    half4 yellow = content.eval(refractedCoord + step1);
    half4 green = content.eval(refractedCoord);
    half4 cyan = content.eval(refractedCoord - step1);
    half4 blue = content.eval(refractedCoord - step2);
    half4 purple = content.eval(refractedCoord - dispersedCoord);

    half4 color = half4(
        (red.r + orange.r + yellow.r) * INV_3_5 + purple.r * INV_7,
        (yellow.g + green.g + cyan.g) * INV_3_5 + orange.g * INV_7,
        (cyan.b + blue.b + purple.b) * INV_3,
        (red.a + orange.a + yellow.a + green.a + cyan.a + blue.a + purple.a) * INV_7
    );

    // Samples can have different alpha. Keep the reconstructed color premultiplied.
    color.rgb = clamp(color.rgb, half3(0.0), half3(color.a));
    return applyColorControls(color);
}"""

@Language("AGSL")
internal const val DefaultHighlightShaderString = """
uniform float2 halfSize;
uniform float minHalfSize;
uniform float4 cornerRadii;
layout(color) uniform half4 color;
uniform float2 lightNormal;
uniform float falloff;

$RoundedRectGradSDF

half4 main(float2 coord) {
    float2 centeredCoord = coord - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);

    float gradRadius = min(radius * 1.5, minHalfSize);
    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
    float d = dot(grad, lightNormal);
    float absD = clamp(abs(d), 0.0, 1.0);
    float intensity = (falloff <= 0.0) ? 1.0 : ((falloff == 1.0) ? absD : pow(absD, falloff));
    return color * half(intensity);
}"""

@Language("AGSL")
internal const val AmbientHighlightShaderString = """
uniform float2 halfSize;
uniform float minHalfSize;
uniform float4 cornerRadii;
uniform float2 lightNormal;
uniform float falloff;

$RoundedRectGradSDF

half4 main(float2 coord) {
    float2 centeredCoord = coord - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);

    float gradRadius = min(radius * 1.5, minHalfSize);
    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
    float d = dot(grad, lightNormal);
    float absD = clamp(abs(d), 0.0, 1.0);
    float intensity = (falloff <= 0.0) ? 1.0 : ((falloff == 1.0) ? absD : pow(absD, falloff));
    half t = half(step(0.0, d));
    return half4(t, t, t, 1.0) * half(intensity);
}"""
