package dev.nikonsnap.ui.components

import android.graphics.RuntimeShader
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.nikonsnap.camera.SensorFormat
import dev.nikonsnap.ui.theme.NikonsnapColors
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class AuroraMood {
    STANDBY,
    READY,
    SEARCHING,
    CONNECTED,
    GALLERY,
    TRANSFER,
}

private const val AURORA_AGSL = """
uniform float2 iResolution;
uniform float iTime;
uniform float iIntensity;
uniform float3 iPrimary;
uniform float3 iSecondary;

float veil(float s, float lead, float trail) {
    float sg = s < 0.0 ? lead : trail;
    return exp(-(s * s) / (sg * sg));
}

float hash21(float2 p) {
    return fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453);
}

half4 main(float2 fragCoord) {
    float2 res = max(iResolution, float2(1.0, 1.0));
    float2 uv = fragCoord / res;
    float2 p = (fragCoord - 0.5 * res) / max(res.y, 1.0) * 2.0;
    p.y = -p.y;
    float2 p0 = p;

    float2 w = p;
    w += 0.12 * float2(sin(1.7 * p.y + iTime + 0.6), cos(1.4 * p.x - iTime + 1.9));
    w += 0.06 * float2(sin(2.4 * w.y - iTime + 2.4 + 0.9 * w.x), cos(2.6 * w.x + iTime + 0.4));

    float breath = 0.5 + 0.5 * sin(iTime - 1.1);
    float upperMask = smoothstep(0.84, 0.02, uv.y);

    float2 nA = normalize(float2(0.84, 0.40));
    float2 tA = float2(-nA.y, nA.x);
    float along = dot(w, tA);
    float sA = dot(w, nA) - 0.10 - 0.06 * sin(iTime + 0.4) + 0.10 * sin(1.5 * along + iTime + 1.0);
    float ribbonA = veil(sA, 0.34 + 0.05 * breath, 0.48 + 0.07 * breath);
    float shimmer = 0.85 + 0.15 * sin(1.3 * along - iTime + 0.5);
    float lumA = ribbonA * shimmer * (0.88 + 0.12 * breath);

    float2 nB = normalize(float2(0.50, -0.86));
    float sB = dot(w, nB) + 0.24 + 0.09 * sin(iTime + 2.5) + 0.14 * sin(1.3 * dot(w, float2(-nB.y, nB.x)) - iTime);
    float ribbonB = veil(sB, 0.52, 0.42) * (0.76 + 0.24 * sin(iTime + 3.2));

    float c1 = sA + 0.03 - 0.05 * sin(2.0 * along + iTime + 0.8);
    float crease = exp(-(c1 * c1) / 0.020) * (0.5 + 0.5 * sin(1.4 * along + iTime + 4.0)) * ribbonA;

    float3 base = mix(float3(0.052, 0.060, 0.085), float3(0.035, 0.039, 0.052), smoothstep(0.0, 0.65, uv.y));
    base = mix(base, float3(0.024, 0.027, 0.036), smoothstep(0.58, 1.0, uv.y));

    float3 col = base;
    col += iSecondary * pow(max(ribbonB, 0.0001), 1.4) * 0.16 * upperMask * iIntensity;
    col += iPrimary * smoothstep(0.08, 0.88, lumA) * 0.18 * upperMask * iIntensity;
    col += iPrimary * pow(max(lumA, 0.0001), 2.1) * 0.22 * upperMask * iIntensity;
    col += mix(iPrimary, float3(0.76, 0.82, 0.92), 0.45) * crease * 0.08 * upperMask * iIntensity;

    float2 vp = p0 * float2(0.85, 0.58);
    col *= clamp(1.0 - 0.18 * dot(vp, vp), 0.0, 1.0);

    float gr = hash21(fragCoord) - 0.5;
    col += gr * (1.2 / 255.0);
    return half4(clamp(col, 0.0, 1.0), 1.0);
}
"""

private const val FULLSCREEN_OPTICAL_WAVE_AGSL = """
uniform float2 iResolution;
uniform float2 iCenter;
uniform float iTime;
uniform float iActive;
uniform float iPulse;
uniform float iPortal;
uniform float3 iPrimary;
uniform float3 iSecondary;

float3 iridescence(float phase) {
    float3 c = 0.5 + 0.5 * cos(6.283185 * (phase + float3(0.00, 0.33, 0.67)));
    return pow(max(c, float3(0.0001)), float3(1.65));
}

float waveField(float dist, float ang, float t) {
    float r1 = pow(max(0.5 + 0.5 * sin(dist * 10.5 - 2.0 * t), 0.0001), 2.4);
    float r2 = pow(max(0.5 + 0.5 * cos(dist * 6.4 - t + 0.55 * sin(ang * 2.0 + t)), 0.0001), 2.0);
    float az = 0.62 + 0.38 * cos(ang * 2.0 - t);
    float env = exp(-dist * 1.05) * smoothstep(0.04, 0.22, dist);
    return (r1 * 0.66 + r2 * 0.34) * az * env;
}

float hash21(float2 p) {
    return fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453);
}

half4 main(float2 fragCoord) {
    float2 res = max(iResolution, float2(1.0, 1.0));
    float2 uv = fragCoord / res;
    float scale = max(min(res.x, res.y), 1.0);
    float2 delta = fragCoord - iCenter;
    float d = length(delta) / scale;
    float ang = atan(delta.y, delta.x);

    // Physical 3-channel RGB radial prism dispersion across the optical caustic wave field
    float dR = max(d - 0.018, 0.0);
    float dG = d;
    float dB = d + 0.018;

    float wR = waveField(dR, ang, iTime);
    float wG = waveField(dG, ang, iTime);
    float wB = waveField(dB, ang, iTime);

    float3 prismWave = float3(
        wR * 1.15 + wG * 0.22,
        wG * 0.96 + wR * 0.16 + wB * 0.20,
        wB * 1.22 + wG * 0.26
    );
    float causticBase = wG;

    // Slow diagonal studio lens-flare sweep across the full viewport
    float diag = (uv.x * 0.68 + uv.y * 0.32) - 0.52 - 0.14 * sin(iTime);
    float sweep = exp(-(diag * diag) / 0.065) * (0.55 + 0.45 * smoothstep(0.95, 0.15, d));

    // Crisper glassy prismatic portal shockwave across full screen
    float rWave = 0.16 + iPulse * 1.65;
    float pulseEnv = (1.0 - iPulse) * smoothstep(0.0, 0.04, iPulse);
    float sR = exp(-pow((d - (rWave - 0.016)) / 0.036, 2.0)) * pulseEnv;
    float sG = exp(-pow((d - rWave) / 0.042, 2.0)) * pulseEnv;
    float sB = exp(-pow((d - (rWave + 0.016)) / 0.048, 2.0)) * pulseEnv;
    float3 prismShock = float3(
        sR * 1.15 + sG * 0.20,
        sG * 0.92 + sR * 0.14 + sB * 0.18,
        sB * 1.22 + sG * 0.22
    );
    float shockTrail = exp(-pow((d - (rWave - 0.09)) / 0.085, 2.0)) * pulseEnv * smoothstep(0.03, 0.14, iPulse);

    float portalBoost = 0.12 + 0.16 * iPortal + 0.08 * iActive;

    float3 obsTop = float3(0.060, 0.070, 0.096);
    float3 obsMid = float3(0.035, 0.039, 0.053);
    float3 obsEdge = float3(0.020, 0.022, 0.030);
    float3 col = mix(obsTop, obsMid, smoothstep(0.0, 0.55, uv.y));
    col = mix(col, obsEdge, smoothstep(0.45, 1.15, d));

    float lensHalo = exp(-d * d * 2.8);
    col += mix(iSecondary, iPrimary, 0.52) * lensHalo * (0.12 + 0.12 * iPortal + 0.06 * iActive);

    // Anisotropic multi-coated iridescent glass halo hugging the open lens rim
    float openHalo = exp(-pow((d - 0.295) / 0.075, 2.0)) * iPortal * (0.55 + 0.45 * cos(ang * 2.0 - iTime));
    float3 haloIris = iridescence(ang / 6.283185 - iTime / 6.283185 + d * 1.10);
    col += haloIris * openHalo * 0.14;

    // Delicate concentric optical waves with subtle thin-film iridescence
    float3 waveIris = iridescence(d * 1.30 - iTime / 6.283185);
    float3 tintedCaustic = mix(iPrimary * causticBase, prismWave, 0.58);
    tintedCaustic = mix(tintedCaustic, waveIris * causticBase * 1.05, 0.12 + 0.24 * iPortal);
    col += tintedCaustic * portalBoost;
    col += mix(iPrimary, float3(0.84, 0.88, 0.96), 0.45) * sweep * 0.085;

    // Sleek, jewel-like expanding iridescent prism shockwave (preserves headline contrast)
    float3 shockIris = iridescence(ang / 6.283185 + d * 1.50 - iPulse * 0.85 - iTime / 6.283185);
    float shockAmp = sR * 0.34 + sG * 0.38 + sB * 0.34;
    float3 iridescedShock = mix(prismShock, shockIris * shockAmp * 1.18, 0.58);
    col += mix(iPrimary * sG, iridescedShock, 0.82) * (0.28 + 0.12 * iPortal);
    col += mix(iSecondary, shockIris, 0.48) * shockTrail * 0.12;

    float gr = hash21(fragCoord) - 0.5;
    col += gr * (1.2 / 255.0);
    return half4(clamp(col, 0.0, 1.0), 1.0);
}
"""

private const val ORB_AGSL = """
uniform float2 iResolution;
uniform float iTime;
uniform float iActive;
uniform float iPress;
uniform float iShutter;
uniform float iPortal;
uniform float iOpen;
uniform float iSensorScale;
uniform float3 iCore;
uniform float3 iRim;

float3 iridescence(float phase) {
    float3 c = 0.5 + 0.5 * cos(6.283185 * (phase + float3(0.00, 0.33, 0.67)));
    return pow(max(c, float3(0.0001)), float3(1.65));
}

float sdRoundBox(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

half4 main(float2 fragCoord) {
    float2 res = max(iResolution, float2(1.0, 1.0));
    float radiusPx = 0.5 * min(res.x, res.y);
    float2 p = (fragCoord - 0.5 * res) / max(radiusPx, 1.0);
    float r = length(p);

    float aa = 2.0 / max(radiusPx, 1.0);
    float mask = 1.0 - smoothstep(1.0 - aa, 1.0, r);
    if (mask <= 0.001) {
        return half4(0.0);
    }

    float z = sqrt(max(1.0 - r * r, 0.0));
    float rimAngle = atan(p.y, p.x);

    // 1. Deep light-absorbing mirrorless sensor chamber & outer baffle ridges
    float3 col = float3(0.020, 0.023, 0.032) * (0.76 + 0.24 * z);
    float baffle = smoothstep(0.62, 0.96, r) * (0.5 + 0.5 * sin(r * 46.0));
    col += float3(0.014, 0.016, 0.022) * baffle;

    // Sensor physical footprint scaled by format (FX 1.00 = 36x24mm, DX 0.66 = 23.5x15.7mm)
    float2 dieHalf = float2(0.600, 0.400) * iSensorScale;
    float2 troughHalf = dieHalf + float2(0.018, 0.018);
    float2 pkgHalf = dieHalf + float2(0.068, 0.068);
    float pkgCorner = mix(0.020, 0.024, clamp((iSensorScale - 0.66) / 0.34, 0.0, 1.0));

    // 2. Slim ceramic sensor carrier package + recessed chamber shadow
    float dPkg = sdRoundBox(p, pkgHalf, pkgCorner);
    float chamberShadow = exp(-max(dPkg, 0.0) * 16.0) * 0.55;
    col *= 1.0 - chamberShadow * 0.65;

    float pkgMask = 1.0 - smoothstep(-aa, aa, dPkg);
    float3 pkgCol = float3(0.056, 0.061, 0.076) * (0.84 + 0.16 * clamp(-p.x * 0.7 - p.y * 0.9, -1.0, 1.0));
    float pkgRim = exp(-abs(dPkg) / (aa * 1.4)) * (0.14 + 0.14 * clamp(-p.x - p.y, 0.0, 1.0));
    pkgCol += float3(0.24, 0.27, 0.34) * pkgRim;
    col = mix(col, pkgCol, pkgMask);

    // 3. Recessed matte black trough framing the active silicon die
    float dTrough = sdRoundBox(p, troughHalf, 0.012);
    float troughMask = 1.0 - smoothstep(-aa, aa, dTrough);
    col = mix(col, float3(0.012, 0.014, 0.020), troughMask);

    // 4. Active 3:2 CMOS silicon die & dichroic IR-cut filter iridescence
    float dDie = sdRoundBox(p, dieHalf, 0.010);
    float dieMask = 1.0 - smoothstep(-aa, aa, dDie);
    float2 sUv = (p / dieHalf) * (1.0 - 0.025 * iPress);

    float3 siliconBase = mix(
        float3(0.024, 0.038, 0.058),
        float3(0.030, 0.062, 0.082),
        0.5 + 0.5 * (sUv.x * 0.4 - sUv.y * 0.5)
    );

    float openLight = 0.20 + 0.58 * smoothstep(0.08, 0.92, iOpen) + 0.26 * iPortal;
    float diagS = (sUv.x * 0.62 + sUv.y * 0.44) - 0.52 * sin(iTime);
    float sheenWide = exp(-(diagS * diagS) / 0.28);
    float sheenSharp = exp(-(diagS * diagS) / 0.026);
    float diagS2 = (sUv.x * 0.46 - sUv.y * 0.56) + 0.42 * cos(iTime + 1.2);
    float sheenOpp = exp(-(diagS2 * diagS2) / 0.18);

    float filmPhase = sUv.x * 0.36 + sUv.y * 0.24 - iTime / 6.283185 + 0.12 * sheenWide;
    float3 sensorIris = iridescence(filmPhase);
    float3 sensorIrisOpp = iridescence(filmPhase + 0.42);

    float gx = pow(max(0.5 + 0.5 * cos(sUv.x * 120.0 * iSensorScale), 0.0001), 4.0);
    float gy = pow(max(0.5 + 0.5 * cos(sUv.y * 80.0 * iSensorScale), 0.0001), 4.0);
    float microGrid = (gx + gy) * 0.5;

    float3 sensorCol = siliconBase;
    sensorCol += sensorIris * sheenWide * (0.28 * openLight);
    sensorCol += sensorIrisOpp * sheenOpp * (0.14 * openLight);
    sensorCol += mix(sensorIris, float3(0.88, 0.94, 1.0), 0.55) * sheenSharp * (0.22 * openLight);
    sensorCol += sensorIris * microGrid * sheenWide * (0.10 * openLight);

    float dieEdge = smoothstep(0.018, 0.0, abs(dDie));
    sensorCol += mix(iCore, sensorIris, 0.55) * dieEdge * (0.26 + 0.16 * iPortal);
    sensorCol += mix(iCore, float3(1.0), 0.70) * iShutter * (0.16 + 0.20 * sheenWide);
    col = mix(col, sensorCol, dieMask);

    // 5. Outer curved front-element glass Fresnel rim & ARNEO peripheral coat
    float fresR = pow(clamp(r * 0.985, 0.0001, 1.0), 3.6);
    float fresG = pow(max(r, 0.0001), 3.6);
    float fresB = pow(clamp(r * 1.015, 0.0001, 1.0), 3.6);
    float edgeBand = smoothstep(0.76, 0.98, r);
    float3 coating = mix(iCore, iRim, 0.5 + 0.5 * sin(rimAngle - iTime));
    float3 rimIris = iridescence(rimAngle / 6.283185 - iTime / 6.283185 + 0.35);

    col = mix(col, mix(float3(0.18, 0.21, 0.28), coating, 0.42), fresG * 0.42);
    col += float3(fresR, fresG, fresB) * mix(coating, rimIris, 0.72) * edgeBand * (0.22 + 0.20 * iPortal + 0.10 * iActive);

    float specTop = exp(-dot(p - float2(-0.46, -0.48), p - float2(-0.46, -0.48)) * 9.5);
    float crescent = smoothstep(0.76, 0.96, r) * smoothstep(0.25, -0.8, p.x + p.y);
    float arneoCoat = exp(-dot(p - float2(0.42, 0.44), p - float2(0.42, 0.44)) * 4.5);
    col += coating * arneoCoat * (0.10 + 0.06 * iActive) * smoothstep(0.45, 0.92, r);
    col += float3(1.0) * (specTop * 0.30 + crescent * 0.32);
    col += float3(1.0) * smoothstep(0.965, 1.0, r) * 0.36;
    return half4(clamp(col, 0.0, 1.0) * mask, mask);
}
"""

/**
 * Calm breathing LED indicator dot modeled after classic camera status LEDs.
 */
@Composable
fun BreathingStatusDot(
    color: Color,
    pulsing: Boolean,
    modifier: Modifier = Modifier,
    dotSize: Dp = 7.dp,
) {
    val pulse = if (pulsing) {
        val transition = rememberInfiniteTransition(label = "status-dot-pulse")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2600, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "dot-breath",
        ).value
    } else {
        0f
    }

    Box(
        modifier = modifier.size(dotSize),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val rDot = size.minDimension / 2f
            val c = Offset(size.width / 2f, size.height / 2f)
            if (pulsing) {
                val rRing = rDot * (1f + 1.4f * pulse)
                val alphaRing = (pulse * 5f).coerceAtMost(1f) * (1f - pulse) * 0.42f
                drawCircle(
                    color = color.copy(alpha = alphaRing),
                    radius = rRing,
                    center = c,
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
            drawCircle(
                color = color,
                radius = rDot,
                center = c,
            )
        }
    }
}

/**
 * Optical viewfinder L-shaped corner AF brackets.
 */
@Composable
fun ViewfinderCornerReticle(
    color: Color,
    modifier: Modifier = Modifier,
    bracketLength: Dp = 11.dp,
    strokeWidth: Dp = 1.dp,
    inset: Dp = 0.dp,
) {
    Canvas(modifier = modifier) {
        val len = bracketLength.toPx()
        val sw = strokeWidth.toPx()
        val pad = inset.toPx()
        val l = pad
        val t = pad
        val r = size.width - pad
        val b = size.height - pad
        if (r <= l || b <= t) return@Canvas

        drawLine(color, Offset(l, t + len), Offset(l, t), sw, StrokeCap.Round)
        drawLine(color, Offset(l, t), Offset(l + len, t), sw, StrokeCap.Round)
        drawLine(color, Offset(r - len, t), Offset(r, t), sw, StrokeCap.Round)
        drawLine(color, Offset(r, t), Offset(r, t + len), sw, StrokeCap.Round)
        drawLine(color, Offset(l, b - len), Offset(l, b), sw, StrokeCap.Round)
        drawLine(color, Offset(l, b), Offset(l + len, b), sw, StrokeCap.Round)
        drawLine(color, Offset(r - len, b), Offset(r, b), sw, StrokeCap.Round)
        drawLine(color, Offset(r, b), Offset(r, b - len), sw, StrokeCap.Round)
    }
}

/**
 * Restrained AGSL atmospheric backdrop used behind Gallery / Transfer / Settings screens.
 */
@Composable
fun LiquidAuroraBackdrop(
    mood: AuroraMood,
    modifier: Modifier = Modifier,
) {
    val p = NikonsnapColors
    val transition = rememberInfiniteTransition(label = "aurora-backdrop")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 14000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "aurora-phase",
    )

    val targetPrimary = when (mood) {
        AuroraMood.STANDBY -> Color(0xFF7B93B8)
        AuroraMood.READY -> Color(0xFF5FA892)
        AuroraMood.SEARCHING -> Color(0xFF8CAED6)
        AuroraMood.CONNECTED -> Color(0xFFD6B064)
        AuroraMood.GALLERY -> Color(0xFF667A9E)
        AuroraMood.TRANSFER -> Color(0xFFD0A95C)
    }
    val targetSecondary = when (mood) {
        AuroraMood.STANDBY -> Color(0xFF3E4C6E)
        AuroraMood.READY -> Color(0xFF6B85A8)
        AuroraMood.SEARCHING -> Color(0xFFC8A86E)
        AuroraMood.CONNECTED -> Color(0xFF5D769E)
        AuroraMood.GALLERY -> Color(0xFF3A445E)
        AuroraMood.TRANSFER -> Color(0xFF4B6488)
    }
    val targetIntensity = when (mood) {
        AuroraMood.STANDBY -> 0.70f
        AuroraMood.READY -> 0.78f
        AuroraMood.SEARCHING -> 0.85f
        AuroraMood.CONNECTED -> 0.78f
        AuroraMood.GALLERY -> 0.24f
        AuroraMood.TRANSFER -> 0.55f
    }

    val primary by animateColorAsState(targetPrimary, tween(700), label = "aurora-p")
    val secondary by animateColorAsState(targetSecondary, tween(700), label = "aurora-s")
    val intensity by animateFloatAsState(targetIntensity, tween(700), label = "aurora-i")

    val shader = remember {
        runCatching { RuntimeShader(AURORA_AGSL) }.getOrNull()
    }
    val shaderBrush = remember(shader) {
        shader?.let { ShaderBrush(it) }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        if (shader != null && shaderBrush != null) {
            shader.setFloatUniform("iResolution", size.width, size.height)
            shader.setFloatUniform("iTime", phase)
            shader.setFloatUniform("iIntensity", intensity)
            shader.setFloatUniform("iPrimary", primary.red, primary.green, primary.blue)
            shader.setFloatUniform("iSecondary", secondary.red, secondary.green, secondary.blue)
            drawRect(brush = shaderBrush)
        } else {
            drawRect(
                brush = Brush.verticalGradient(
                    listOf(p.canvasTop, p.canvasMid, p.canvasBottom)
                )
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(primary.copy(alpha = 0.14f * intensity), Color.Transparent),
                    center = Offset(size.width * 0.70f, size.height * 0.22f),
                    radius = size.maxDimension * 0.52f,
                ),
                center = Offset(size.width * 0.70f, size.height * 0.22f),
                radius = size.maxDimension * 0.52f,
            )
        }
    }
}

/**
 * Full-screen edge-to-edge monumental optical camera stage behind [ConnectScreen]:
 * Layers AGSL RGB chromatic prism caustic waves + 9-blade optical diffraction bloom,
 * giant off-edge 120-tick focus barrel, mid 72-tick Nikon mount ring, inner breathing aperture
 * reticle, and delicate 3-ring chromatic refraction shockwave triplet locked to [lensCenterPx].
 */
@Composable
fun FullScreenOpticalStage(
    mode: BeaconMode,
    lensCenterPx: Offset,
    shutterActuation: Float,
    pulseProgress: Float,
    portalOpen: Float,
    modifier: Modifier = Modifier,
) {
    val p = NikonsnapColors
    val transition = rememberInfiniteTransition(label = "full-optical-stage")
    val continuousPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 16000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "stage-phase",
    )

    val targetPrimary = when (mode) {
        BeaconMode.CONNECTED -> Color(0xFFE6BE4E)
        BeaconMode.SEARCHING -> Color(0xFF7CA4D8)
        BeaconMode.READY -> Color(0xFF44C786)
        BeaconMode.WARNING -> Color(0xFFE55366)
        BeaconMode.IDLE -> Color(0xFF6B85AE)
    }
    val targetSecondary = when (mode) {
        BeaconMode.CONNECTED -> Color(0xFF5D769E)
        BeaconMode.SEARCHING -> Color(0xFFD6B064)
        BeaconMode.READY -> Color(0xFF6F8EB8)
        BeaconMode.WARNING -> Color(0xFF8C3B48)
        BeaconMode.IDLE -> Color(0xFF3E4C6E)
    }
    val targetActive = when (mode) {
        BeaconMode.CONNECTED -> 1f
        BeaconMode.SEARCHING -> 0.95f
        BeaconMode.READY -> 0.72f
        BeaconMode.WARNING -> 0.75f
        BeaconMode.IDLE -> 0.35f
    }

    val primary by animateColorAsState(targetPrimary, tween(700), label = "stage-p")
    val secondary by animateColorAsState(targetSecondary, tween(700), label = "stage-s")
    val activeEnergy by animateFloatAsState(targetActive, tween(700), label = "stage-active")

    val waveShader = remember {
        runCatching { RuntimeShader(FULLSCREEN_OPTICAL_WAVE_AGSL) }.getOrNull()
    }
    val waveBrush = remember(waveShader) {
        waveShader?.let { ShaderBrush(it) }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        val center = if (lensCenterPx.isSpecified) {
            lensCenterPx
        } else {
            Offset(size.width * 0.5f, size.height * 0.44f)
        }

        // Layer 1: Full-screen AGSL RGB prism caustic waves & diffraction petals
        if (waveShader != null && waveBrush != null) {
            waveShader.setFloatUniform("iResolution", size.width, size.height)
            waveShader.setFloatUniform("iCenter", center.x, center.y)
            waveShader.setFloatUniform("iTime", continuousPhase)
            waveShader.setFloatUniform("iActive", activeEnergy)
            waveShader.setFloatUniform("iPulse", pulseProgress.coerceIn(0f, 1f))
            waveShader.setFloatUniform("iPortal", portalOpen.coerceIn(0f, 1f))
            waveShader.setFloatUniform("iPrimary", primary.red, primary.green, primary.blue)
            waveShader.setFloatUniform("iSecondary", secondary.red, secondary.green, secondary.blue)
            drawRect(brush = waveBrush)
        } else {
            drawRect(
                brush = Brush.verticalGradient(listOf(p.canvasTop, p.canvasMid, p.canvasBottom))
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(primary.copy(alpha = 0.14f * activeEnergy), Color.Transparent),
                    center = center,
                    radius = size.maxDimension * 0.55f,
                ),
                center = center,
                radius = size.maxDimension * 0.55f,
            )
        }

        // Layer 2: Monumental edge-to-edge machined camera lens-barrel geometry
        val outerFocusR = size.width * 0.62f + shutterActuation * 4.dp.toPx() + portalOpen * 10.dp.toPx()
        val midMountR = size.width * 0.43f + portalOpen * 5.dp.toPx()
        val innerBreathOffset = 2.5.dp.toPx() * sin(continuousPhase.toDouble()).toFloat()
        val innerApertureR = 122.dp.toPx() + innerBreathOffset

        val outerRotationRad = if (mode == BeaconMode.SEARCHING) {
            continuousPhase * (1.0 / 3.0)
        } else {
            (2.8 * PI / 180.0) * sin(continuousPhase.toDouble())
        }
        val midRotationRad = if (mode == BeaconMode.SEARCHING) {
            -continuousPhase * 0.5
        } else {
            -(1.8 * PI / 180.0) * cos(continuousPhase.toDouble())
        }

        val outerRingColor = if (mode == BeaconMode.CONNECTED) {
            p.goldStart.copy(alpha = 0.16f)
        } else {
            p.ink.copy(alpha = 0.08f)
        }
        drawCircle(
            color = outerRingColor,
            radius = outerFocusR,
            center = center,
            style = Stroke(width = 0.75.dp.toPx()),
        )

        val outerTicks = 120
        val outerStrokeW = 0.7.dp.toPx()
        for (i in 0 until outerTicks) {
            val theta = outerRotationRad + i * (2.0 * PI / outerTicks)
            val isMajor = i % 10 == 0
            val len = if (isMajor) 10.dp.toPx() else 5.5.dp.toPx()
            val c = when {
                mode == BeaconMode.CONNECTED && isMajor -> p.goldStart.copy(alpha = 0.32f)
                mode == BeaconMode.CONNECTED -> p.goldStart.copy(alpha = 0.14f)
                isMajor -> p.ink.copy(alpha = 0.16f)
                else -> p.ink.copy(alpha = 0.08f)
            }
            val cosA = cos(theta).toFloat()
            val sinA = sin(theta).toFloat()
            drawLine(
                color = c,
                start = Offset(center.x + (outerFocusR - len * 0.5f) * cosA, center.y + (outerFocusR - len * 0.5f) * sinA),
                end = Offset(center.x + (outerFocusR + len * 0.5f) * cosA, center.y + (outerFocusR + len * 0.5f) * sinA),
                strokeWidth = outerStrokeW,
                cap = StrokeCap.Round,
            )
        }

        rotate(
            degrees = (-(continuousPhase * (180.0 / PI)) * 1.0).toFloat(),
            pivot = center,
        ) {
            drawArc(
                brush = Brush.sweepGradient(
                    0.0f to Color.Transparent,
                    0.15f to lerp(p.ink, primary, 0.55f).copy(alpha = 0.15f),
                    0.30f to Color.Transparent,
                    1.0f to Color.Transparent,
                    center = center,
                ),
                startAngle = 0f,
                sweepAngle = 110f,
                useCenter = false,
                topLeft = Offset(center.x - outerFocusR, center.y - outerFocusR),
                size = Size(outerFocusR * 2f, outerFocusR * 2f),
                style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round),
            )
        }

        val midRingColor = if (mode == BeaconMode.CONNECTED) {
            p.goldStart.copy(alpha = 0.28f)
        } else {
            p.ink.copy(alpha = 0.12f)
        }
        drawCircle(
            color = midRingColor,
            radius = midMountR,
            center = center,
            style = Stroke(width = 0.85.dp.toPx()),
        )

        val midTicks = 72
        val midStrokeW = 0.65.dp.toPx()
        for (i in 0 until midTicks) {
            val theta = midRotationRad + i * (2.0 * PI / midTicks)
            val isCardinal = i % 18 == 0
            val len = if (isCardinal) 6.dp.toPx() else 3.dp.toPx()
            val c = when {
                mode == BeaconMode.CONNECTED && isCardinal -> p.goldStart.copy(alpha = 0.52f)
                mode == BeaconMode.CONNECTED -> p.goldStart.copy(alpha = 0.22f)
                isCardinal -> p.ink.copy(alpha = 0.26f)
                else -> p.ink.copy(alpha = 0.11f)
            }
            val cosA = cos(theta).toFloat()
            val sinA = sin(theta).toFloat()
            drawLine(
                color = c,
                start = Offset(center.x + (midMountR - len * 0.5f) * cosA, center.y + (midMountR - len * 0.5f) * sinA),
                end = Offset(center.x + (midMountR + len * 0.5f) * cosA, center.y + (midMountR + len * 0.5f) * sinA),
                strokeWidth = midStrokeW,
                cap = StrokeCap.Round,
            )
        }

        drawCircle(
            color = p.goldStart.copy(alpha = if (mode == BeaconMode.IDLE) 0.65f else 1f),
            radius = 2.dp.toPx(),
            center = Offset(center.x, center.y - midMountR - 9.dp.toPx()),
        )

        val midArcColor = if (mode == BeaconMode.CONNECTED) p.goldStart else primary
        rotate(
            degrees = (continuousPhase * (180.0 / PI) * (if (mode == BeaconMode.SEARCHING) 2.0 else 1.0)).toFloat(),
            pivot = center,
        ) {
            drawArc(
                brush = Brush.sweepGradient(
                    0.0f to Color.Transparent,
                    0.16f to midArcColor.copy(alpha = if (mode == BeaconMode.SEARCHING) 0.85f else 0.44f),
                    0.26f to Color.Transparent,
                    1.0f to Color.Transparent,
                    center = center,
                ),
                startAngle = 0f,
                sweepAngle = 96f,
                useCenter = false,
                topLeft = Offset(center.x - midMountR, center.y - midMountR),
                size = Size(midMountR * 2f, midMountR * 2f),
                style = Stroke(width = if (mode == BeaconMode.SEARCHING) 1.8.dp.toPx() else 1.2.dp.toPx(), cap = StrokeCap.Round),
            )
        }
        if (mode == BeaconMode.SEARCHING) {
            rotate(
                degrees = (continuousPhase * (180.0 / PI) * 2.0 + 180.0).toFloat(),
                pivot = center,
            ) {
                drawArc(
                    brush = Brush.sweepGradient(
                        0.0f to Color.Transparent,
                        0.16f to secondary.copy(alpha = 0.72f),
                        0.26f to Color.Transparent,
                        1.0f to Color.Transparent,
                        center = center,
                    ),
                    startAngle = 0f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(center.x - midMountR, center.y - midMountR),
                    size = Size(midMountR * 2f, midMountR * 2f),
                    style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }

        if (mode == BeaconMode.CONNECTED) {
            val mountIris = listOf(
                Color(0xFF66D4FF).copy(alpha = 0.38f),
                Color(0xFFA288FF).copy(alpha = 0.38f),
                Color(0xFFF28EC8).copy(alpha = 0.38f),
                Color(0xFFE6BE4E).copy(alpha = 0.38f),
                Color(0xFF6CE0C8).copy(alpha = 0.38f),
                Color(0xFF66D4FF).copy(alpha = 0.38f),
            )
            rotate(
                degrees = -(continuousPhase * (180.0 / PI)).toFloat(),
                pivot = center,
            ) {
                drawCircle(
                    brush = Brush.sweepGradient(colors = mountIris, center = center),
                    radius = innerApertureR,
                    center = center,
                    style = Stroke(width = 1.0.dp.toPx()),
                )
            }
        } else {
            drawCircle(
                color = p.hairline,
                radius = innerApertureR,
                center = center,
                style = Stroke(width = 0.75.dp.toPx()),
            )
        }

        val afPulseOffset = if (mode == BeaconMode.SEARCHING) 3.dp.toPx() * sin(continuousPhase * 4.0).toFloat() else 0f
        val brBoxHalf = 128.dp.toPx() + afPulseOffset
        val brLen = 12.dp.toPx()
        val brStroke = 1.dp.toPx()
        val brColor = if (mode == BeaconMode.CONNECTED) p.goldStart.copy(alpha = 0.36f) else p.ink.copy(alpha = 0.18f)
        val l = center.x - brBoxHalf
        val r = center.x + brBoxHalf
        val t = center.y - brBoxHalf
        val b = center.y + brBoxHalf
        drawLine(brColor, Offset(l, t + brLen), Offset(l, t), brStroke, StrokeCap.Round)
        drawLine(brColor, Offset(l, t), Offset(l + brLen, t), brStroke, StrokeCap.Round)
        drawLine(brColor, Offset(r - brLen, t), Offset(r, t), brStroke, StrokeCap.Round)
        drawLine(brColor, Offset(r, t), Offset(r, t + brLen), brStroke, StrokeCap.Round)
        drawLine(brColor, Offset(l, b - brLen), Offset(l, b), brStroke, StrokeCap.Round)
        drawLine(brColor, Offset(l, b), Offset(l + brLen, b), brStroke, StrokeCap.Round)
        drawLine(brColor, Offset(r - brLen, b), Offset(r, b), brStroke, StrokeCap.Round)
        drawLine(brColor, Offset(r, b), Offset(r, b - brLen), brStroke, StrokeCap.Round)

        // 2D. Delicate 3-ring chromatic & iridescent hairline triplet expanding across full screen
        if (pulseProgress in 0.005f..0.995f) {
            val baseR = 106.dp.toPx()
            val rPulse = baseR + (size.maxDimension * 1.05f - baseR) * pulseProgress
            val ringAlpha = (1f - pulseProgress) * 0.65f
            val sw = 1.1.dp.toPx()
            val bandGap = 3.dp.toPx()
            val centerIrisColors = listOf(
                Color(0xFF6CE0FF).copy(alpha = ringAlpha * 0.95f),
                Color(0xFFA68BFF).copy(alpha = ringAlpha * 0.95f),
                Color(0xFFF28BC6).copy(alpha = ringAlpha * 0.95f),
                Color(0xFFF2C96B).copy(alpha = ringAlpha * 0.95f),
                Color(0xFF6EE6C8).copy(alpha = ringAlpha * 0.95f),
                Color(0xFF6CE0FF).copy(alpha = ringAlpha * 0.95f),
            )

            drawCircle(
                color = Color(0xFFF2A07B).copy(alpha = ringAlpha * 0.82f),
                radius = (rPulse - bandGap).coerceAtLeast(1f),
                center = center,
                style = Stroke(width = sw),
            )
            rotate(
                degrees = (continuousPhase * (180.0 / PI)).toFloat(),
                pivot = center,
            ) {
                drawCircle(
                    brush = Brush.sweepGradient(colors = centerIrisColors, center = center),
                    radius = rPulse,
                    center = center,
                    style = Stroke(width = 1.25.dp.toPx()),
                )
            }
            drawCircle(
                color = Color(0xFF78B8FF).copy(alpha = ringAlpha * 0.80f),
                radius = rPulse + bandGap,
                center = center,
                style = Stroke(width = sw),
            )
        }
    }
}

/**
 * Grand 212dp interactive optical front-lens dome paired with [FullScreenOpticalStage]:
 * Curved Fresnel RGB glass-prism dome, unhurried 9-blade overlapping mechanical iris
 * unfolding from f/11 and opening into the optical world, and strictly dead-centered bespoke reticle.
 */
@Composable
fun MonumentalOpticalLensCore(
    mode: BeaconMode,
    contentDescription: String,
    shutterActuation: Animatable<Float, *>,
    irisReveal: Float,
    portalExpand: Float,
    portalGlow: Float,
    onTriggerShutterAndPulse: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    sensorFormat: SensorFormat = SensorFormat.FX,
) {
    val p = NikonsnapColors
    val haptics = rememberCameraHaptics()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()

    val pressScale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.955f else 1f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 420f),
        label = "lens-core-scale",
    )

    val transition = rememberInfiniteTransition(label = "lens-core-motion")
    val orbPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 14000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "lens-orb-phase",
    )
    val irisBreathPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 7200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "lens-iris-breath",
    )

    val targetCore = when (mode) {
        BeaconMode.CONNECTED -> Color(0xFFE6BE4E)
        BeaconMode.SEARCHING -> Color(0xFF7AA2D4)
        BeaconMode.READY -> Color(0xFF34C77B)
        BeaconMode.WARNING -> Color(0xFFE55366)
        BeaconMode.IDLE -> Color(0xFF6B85AE)
    }
    val targetRim = when (mode) {
        BeaconMode.CONNECTED -> Color(0xFFC99D2E)
        BeaconMode.SEARCHING -> Color(0xFFD6B064)
        BeaconMode.READY -> Color(0xFF6F9E8C)
        BeaconMode.WARNING -> Color(0xFFC96D7B)
        BeaconMode.IDLE -> Color(0xFF9AB4D8)
    }
    val targetActive = when (mode) {
        BeaconMode.CONNECTED, BeaconMode.SEARCHING -> 1f
        BeaconMode.READY -> 0.72f
        BeaconMode.WARNING -> 0.75f
        BeaconMode.IDLE -> 0.34f
    }
    val targetApertureOpenness = when (mode) {
        BeaconMode.CONNECTED -> 0.85f
        BeaconMode.SEARCHING -> 0.42f + 0.05f * sin(irisBreathPhase * 2.0).toFloat()
        BeaconMode.READY -> 0.24f
        BeaconMode.IDLE, BeaconMode.WARNING -> 0.14f
    }

    val coreColor by animateColorAsState(targetCore, tween(700), label = "lens-core")
    val rimColor by animateColorAsState(targetRim, tween(700), label = "lens-rim")
    val activeEnergy by animateFloatAsState(targetActive, tween(700), label = "lens-energy")
    val sensorScale by animateFloatAsState(
        targetValue = sensorFormat.opticalScale,
        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        label = "lens-sensor-scale",
    )
    val baseApertureOpenness by animateFloatAsState(
        targetValue = targetApertureOpenness,
        animationSpec = tween(durationMillis = 1650, easing = FastOutSlowInEasing),
        label = "lens-aperture",
    )

    val orbShader = remember {
        runCatching { RuntimeShader(ORB_AGSL) }.getOrNull()
    }
    val orbBrush = remember(orbShader) {
        orbShader?.let { ShaderBrush(it) }
    }

    Box(
        modifier = modifier
            .size(212.dp)
            .semantics { this.contentDescription = contentDescription }
            .graphicsLayer {
                val portalScaleBoost = 1f + portalExpand.coerceIn(0f, 1f) * 0.04f
                scaleX = pressScale * portalScaleBoost
                scaleY = pressScale * portalScaleBoost
            }
            .clip(CircleShape)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
            ) {
                haptics.shutterRelease()
                onTriggerShutterAndPulse()
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val effPortal = (portalGlow + portalExpand).coerceIn(0f, 1f)
            val lensR = size.minDimension / 2f
            val center = Offset(lensR, lensR)
            val clipRadius = (lensR - 3.dp.toPx()).coerceAtLeast(16f)
            val breathAmp = if (mode == BeaconMode.CONNECTED) 0.025f else 0.015f
            val breathOffset = breathAmp * sin(irisBreathPhase.toDouble()).toFloat()
            val revealFrac = irisReveal.coerceIn(0f, 1f)
            val expandFrac = portalExpand.coerceIn(0f, 1f)
            val revealedOpen = 0.14f + ((baseApertureOpenness + breathOffset) - 0.14f) * revealFrac
            val effectiveOpen = (revealedOpen - shutterActuation.value * 0.12f + expandFrac * 0.30f)
                .coerceIn(0.11f, 0.96f)
            val openFrac = ((effectiveOpen - 0.14f) / (0.96f - 0.14f)).coerceIn(0f, 1f)
            val irisRadius = clipRadius * effectiveOpen
            val baseTwistRad = ((effectiveOpen * 54.0 + 2.5 * sin(irisBreathPhase.toDouble())) * PI / 180.0)

            // 1. Recessed optical chamber & FX/DX 3:2 CMOS Sensor behind the iris
            val dieHalfW = 0.600f * sensorScale * lensR
            val dieHalfH = 0.400f * sensorScale * lensR
            if (orbShader != null && orbBrush != null) {
                orbShader.setFloatUniform("iResolution", size.width, size.height)
                orbShader.setFloatUniform("iTime", orbPhase)
                orbShader.setFloatUniform("iActive", activeEnergy)
                orbShader.setFloatUniform("iPress", if (pressed) 1f else 0f)
                orbShader.setFloatUniform("iShutter", shutterActuation.value)
                orbShader.setFloatUniform("iPortal", effPortal)
                orbShader.setFloatUniform("iOpen", openFrac)
                orbShader.setFloatUniform("iSensorScale", sensorScale)
                orbShader.setFloatUniform("iCore", coreColor.red, coreColor.green, coreColor.blue)
                orbShader.setFloatUniform("iRim", rimColor.red, rimColor.green, rimColor.blue)
                drawRect(brush = orbBrush)
            } else {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFF0A0D14), Color(0xFF08090E), Color(0xFF06070A)),
                        center = Offset(size.width * 0.36f, size.height * 0.34f),
                        radius = lensR * 1.1f,
                    ),
                    radius = lensR,
                    center = center,
                )
                val pkgHalfW = dieHalfW + 0.068f * lensR
                val pkgHalfH = dieHalfH + 0.068f * lensR
                drawRoundRect(
                    color = Color(0xFF141720),
                    topLeft = Offset(center.x - pkgHalfW, center.y - pkgHalfH),
                    size = Size(pkgHalfW * 2f, pkgHalfH * 2f),
                    cornerRadius = CornerRadius(lensR * 0.024f, lensR * 0.024f),
                )
                drawRoundRect(
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xFF112034), Color(0xFF1A3A48), Color(0xFF112034)),
                        start = Offset(center.x - dieHalfW, center.y - dieHalfH),
                        end = Offset(center.x + dieHalfW, center.y + dieHalfH),
                    ),
                    topLeft = Offset(center.x - dieHalfW, center.y - dieHalfH),
                    size = Size(dieHalfW * 2f, dieHalfH * 2f),
                    cornerRadius = CornerRadius(lensR * 0.010f, lensR * 0.010f),
                )
            }

            // 2. Sculptural 9-blade machined titanium iris (f/11 closed -> f/1.2 wide open)
            val bladeCount = 9
            val vertices = Array(bladeCount) { idx ->
                val angle = baseTwistRad + idx * (2.0 * PI / bladeCount)
                Offset(
                    x = (irisRadius * cos(angle)).toFloat(),
                    y = (irisRadius * sin(angle)).toFloat(),
                )
            }

            val outerRingR = clipRadius * 1.06f
            val rimFwd = Array(bladeCount) { k ->
                val a = vertices[k]
                val b = vertices[(k + 1) % bladeCount]
                val dx = b.x - a.x
                val dy = b.y - a.y
                val segLen = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1e-3f)
                val ux = dx / segLen
                val uy = dy / segLen
                val proj = a.x * ux + a.y * uy
                val distSq = a.x * a.x + a.y * a.y
                val disc = (proj * proj - distSq + outerRingR * outerRingR).coerceAtLeast(0f)
                val tRim = -proj + sqrt(disc)
                Offset(a.x + tRim * ux, a.y + tRim * uy)
            }

            val glassClipPath = Path().apply {
                addOval(
                    Rect(
                        left = center.x - clipRadius,
                        top = center.y - clipRadius,
                        right = center.x + clipRadius,
                        bottom = center.y + clipRadius,
                    )
                )
            }

            clipPath(glassClipPath) {
                // FX / DX sensor carrier gold micro-pins & corner alignment marks (under iris blades)
                val pinAlpha = (0.18f + 0.28f * openFrac + 0.10f * effPortal).coerceIn(0f, 0.52f)
                val pinCol = p.goldStart.copy(alpha = pinAlpha)
                val pinLen = 2.6.dp.toPx()
                val pinStroke = 0.8.dp.toPx()

                val hPins = if (sensorFormat == SensorFormat.DX) 12 else 16
                val yTopPin = center.y - (dieHalfH + 0.043f * lensR)
                val yBotPin = center.y + (dieHalfH + 0.043f * lensR)
                for (i in 0 until hPins) {
                    val frac = -1f + 2f * (i / (hPins - 1).toFloat())
                    val px = center.x + frac * dieHalfW * 0.85f
                    drawLine(
                        color = pinCol,
                        start = Offset(px, yTopPin - pinLen * 0.5f),
                        end = Offset(px, yTopPin + pinLen * 0.5f),
                        strokeWidth = pinStroke,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = pinCol,
                        start = Offset(px, yBotPin - pinLen * 0.5f),
                        end = Offset(px, yBotPin + pinLen * 0.5f),
                        strokeWidth = pinStroke,
                        cap = StrokeCap.Round,
                    )
                }

                val vPins = if (sensorFormat == SensorFormat.DX) 6 else 8
                val xLeftPin = center.x - (dieHalfW + 0.043f * lensR)
                val xRightPin = center.x + (dieHalfW + 0.043f * lensR)
                for (i in 0 until vPins) {
                    val frac = -1f + 2f * (i / (vPins - 1).toFloat())
                    val py = center.y + frac * dieHalfH * 0.775f
                    drawLine(
                        color = pinCol,
                        start = Offset(xLeftPin - pinLen * 0.5f, py),
                        end = Offset(xLeftPin + pinLen * 0.5f, py),
                        strokeWidth = pinStroke,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = pinCol,
                        start = Offset(xRightPin - pinLen * 0.5f, py),
                        end = Offset(xRightPin + pinLen * 0.5f, py),
                        strokeWidth = pinStroke,
                        cap = StrokeCap.Round,
                    )
                }

                val dotOuterR = 1.35.dp.toPx()
                val dotInnerR = 0.65.dp.toPx()
                val dotRingCol = Color(0xFF5A6376).copy(alpha = 0.45f)
                val dotCoreCol = Color(0xFF0A0C12)
                for (sx in listOf(-1f, 1f)) {
                    for (sy in listOf(-1f, 1f)) {
                        val dc = Offset(
                            center.x + sx * (dieHalfW - 0.025f * lensR),
                            center.y + sy * (dieHalfH + 0.043f * lensR),
                        )
                        drawCircle(color = dotRingCol, radius = dotOuterR, center = dc)
                        drawCircle(color = dotCoreCol, radius = dotInnerR, center = dc)
                    }
                }

                val metalAlpha = (0.985f + (0.955f - 0.985f) * openFrac) * (1f - expandFrac * 0.18f)

                // Pass 1: Overlapping brushed metallic iris leaf bodies veiling the lens until open
                for (k in 0 until bladeCount) {
                    val v1 = vertices[(k + 1) % bladeCount]
                    val v2 = vertices[(k + 2) % bladeCount]
                    val p0 = rimFwd[k]
                    val p1 = rimFwd[(k + 1) % bladeCount]

                    val ang0 = atan2(p0.y.toDouble(), p0.x.toDouble())
                    var dAng = atan2(p1.y.toDouble(), p1.x.toDouble()) - ang0
                    while (dAng < 0.0) dAng += 2.0 * PI
                    val midAng = ang0 + dAng * 0.5
                    val pMid = Offset((outerRingR * cos(midAng)).toFloat(), (outerRingR * sin(midAng)).toFloat())

                    val dirLight = (0.5f - 0.5f * ((pMid.x * 0.65f + pMid.y * 0.75f) / outerRingR))
                        .coerceIn(0f, 1f)
                    val parityShift = if (k % 2 == 0) 0.12f else 0f
                    val grainTone = (dirLight * 0.85f + parityShift).coerceIn(0f, 1f)

                    val cInner = Color(0xFF0A0C12).copy(alpha = metalAlpha)
                    val cMid = lerp(Color(0xFF141822), Color(0xFF202634), grainTone).copy(alpha = metalAlpha)
                    val cOuter = Color(0xFF0D1017).copy(alpha = metalAlpha)
                    val bladeBrush = Brush.linearGradient(
                        colors = listOf(cInner, cMid, cOuter),
                        start = center + v1,
                        end = center + pMid,
                    )

                    val bladePath = Path().apply {
                        moveTo(center.x + v1.x, center.y + v1.y)
                        lineTo(center.x + p0.x, center.y + p0.y)
                        lineTo(center.x + pMid.x, center.y + pMid.y)
                        lineTo(center.x + p1.x, center.y + p1.y)
                        lineTo(center.x + v2.x, center.y + v2.y)
                        close()
                    }
                    drawPath(path = bladePath, brush = bladeBrush)
                }

                // Pass 2: Crisp overlap contact shadows tucked cleanly under each blade edge
                val shadowSw = 1.6.dp.toPx()
                val shadowCol = Color.Black.copy(alpha = 0.42f)
                for (k in 0 until bladeCount) {
                    val v1 = vertices[(k + 1) % bladeCount]
                    val p0 = rimFwd[k]
                    drawLine(
                        color = shadowCol,
                        start = center + v1,
                        end = center + p0,
                        strokeWidth = shadowSw,
                        cap = StrokeCap.Round,
                    )
                }

                // Pass 3: Precision 1.0dp machined chamfer bevel along every blade edge with multi-coating iridescence
                val bevelSw = 1.0.dp.toPx()
                for (k in 0 until bladeCount) {
                    val v0 = vertices[k]
                    val p0 = rimFwd[k]
                    val edgeMid = (v0 + p0) * 0.5f
                    val edgeLight = (0.5f - 0.5f * ((edgeMid.x * 0.65f + edgeMid.y * 0.75f) / outerRingR))
                        .coerceIn(0f, 1f)
                    val bevelAlpha = (0.16f + 0.18f * edgeLight + shutterActuation.value * 0.16f + effPortal * 0.08f)
                        .coerceIn(0.10f, 0.52f)
                    val baseBevel = lerp(Color.White, p.goldStart, if (mode == BeaconMode.CONNECTED) 0.35f else 0f)
                    val prismTint = opticalIridescentColor(k / 9f - orbPhase / (2f * PI.toFloat()))
                    val irisMix = ((0.22f + 0.40f * openFrac) * (0.35f + 0.65f * effPortal)).coerceIn(0f, 0.68f)
                    val bevelColor = lerp(baseBevel, prismTint, irisMix).copy(alpha = bevelAlpha)

                    drawLine(
                        color = bevelColor,
                        start = center + v0,
                        end = center + p0,
                        strokeWidth = bevelSw,
                        cap = StrokeCap.Round,
                    )
                }

                // Inner aperture opening iridescent refraction rim aligned exactly to the 9-blade polygon
                if (openFrac > 0.15f) {
                    val ringAlpha = (((openFrac - 0.15f) / 0.85f).coerceIn(0f, 1f) * (0.24f + 0.28f * effPortal))
                        .coerceIn(0f, 0.52f)
                    val phaseShift = (orbPhase / (2.0 * PI)).toFloat()
                    val irisPalette = List(7) { idx ->
                        opticalIridescentColor(idx / 6f - phaseShift).copy(alpha = ringAlpha)
                    }
                    val bloomPalette = irisPalette.map { it.copy(alpha = it.alpha * 0.28f) }
                    val aperturePolyPath = Path().apply {
                        moveTo(center.x + vertices[0].x, center.y + vertices[0].y)
                        for (k in 1 until bladeCount) {
                            lineTo(center.x + vertices[k].x, center.y + vertices[k].y)
                        }
                        close()
                    }
                    drawPath(
                        path = aperturePolyPath,
                        brush = Brush.sweepGradient(colors = bloomPalette, center = center),
                        style = Stroke(width = 3.2.dp.toPx(), join = StrokeJoin.Round),
                    )
                    drawPath(
                        path = aperturePolyPath,
                        brush = Brush.sweepGradient(colors = irisPalette, center = center),
                        style = Stroke(width = 1.15.dp.toPx(), join = StrokeJoin.Round),
                    )
                }

                // 3. Front curved glass meniscus specular crescent layered cleanly OVER the recessed iris blades
                drawArc(
                    brush = Brush.linearGradient(
                        colors = listOf(Color.White.copy(alpha = 0.28f), Color.Transparent),
                        start = Offset(center.x - clipRadius * 0.7f, center.y - clipRadius * 0.7f),
                        end = Offset(center.x + clipRadius * 0.2f, center.y + clipRadius * 0.1f),
                    ),
                    startAngle = 195f,
                    sweepAngle = 82f,
                    useCenter = false,
                    topLeft = Offset(center.x - clipRadius + 3.dp.toPx(), center.y - clipRadius + 3.dp.toPx()),
                    size = Size((clipRadius - 3.dp.toPx()) * 2f, (clipRadius - 3.dp.toPx()) * 2f),
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                )
                drawArc(
                    brush = Brush.linearGradient(
                        colors = listOf(Color.Transparent, lerp(coreColor, rimColor, 0.5f).copy(alpha = 0.24f)),
                        start = Offset(center.x - clipRadius * 0.2f, center.y - clipRadius * 0.2f),
                        end = Offset(center.x + clipRadius * 0.8f, center.y + clipRadius * 0.8f),
                    ),
                    startAngle = 18f,
                    sweepAngle = 68f,
                    useCenter = false,
                    topLeft = Offset(center.x - clipRadius + 4.dp.toPx(), center.y - clipRadius + 4.dp.toPx()),
                    size = Size((clipRadius - 4.dp.toPx()) * 2f, (clipRadius - 4.dp.toPx()) * 2f),
                    style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round),
                )
            }

            drawCircle(
                color = if (mode == BeaconMode.CONNECTED) {
                    p.goldStart.copy(alpha = 0.50f)
                } else {
                    lerp(p.glassBorderTop, coreColor, 0.22f)
                },
                radius = lensR - 0.8.dp.toPx(),
                center = center,
                style = Stroke(width = 1.dp.toPx()),
            )
        }
    }
}

private fun opticalIridescentColor(phase: Float): Color {
    val tau = 2.0 * PI
    val r = (0.5 + 0.5 * cos(tau * phase)).coerceAtLeast(0.0).pow(1.65).toFloat().coerceIn(0f, 1f)
    val g = (0.5 + 0.5 * cos(tau * (phase + 0.33))).coerceAtLeast(0.0).pow(1.65).toFloat().coerceIn(0f, 1f)
    val b = (0.5 + 0.5 * cos(tau * (phase + 0.67))).coerceAtLeast(0.0).pow(1.65).toFloat().coerceIn(0f, 1f)
    return Color(r, g, b)
}
