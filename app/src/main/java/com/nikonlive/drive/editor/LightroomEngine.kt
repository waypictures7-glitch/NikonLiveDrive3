package com.nikonlive.drive.editor

import android.graphics.Bitmap
import com.nikonlive.drive.model.CurvePoint
import com.nikonlive.drive.model.EditParams
import com.nikonlive.drive.model.LightroomRecipe
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure-Kotlin high-accuracy Adobe Lightroom rendering engine.
 * Applies:
 * 1. Extended Basic (Whites, Blacks, Perceptual Vibrance)
 * 2. Presence (Dehaze + Midtone Clarity + Fine Texture local contrast)
 * 3. Tone Curve (Parametric Highlights/Lights/Darks/Shadows + Monotone Cubic Hermite Point Curves RGB/R/G/B)
 * 4. Color Mixer / HSL (8 Lightroom color bands with smooth angular blending)
 * 5. Color Grading (Shadows, Midtones, Highlights, Global Hue/Sat/Lum + Blending & Balance)
 * 6. Skin-tone Face Brightening (0-100%)
 */
object LightroomEngine {

    // Lightroom 8-channel HSL hue centers in degrees
    private val hslCenters = floatArrayOf(0f, 30f, 60f, 120f, 180f, 240f, 275f, 315f)

    fun applyRecipeAndFace(source: Bitmap, params: EditParams): Bitmap {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return source
        val recipe = params.lrRecipe
        val hasRecipe = recipe != null && recipe.isActive()
        val hasFace = params.faceBrighten > 0.5f
        if (!hasRecipe && !hasFace) return source

        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)

        if (hasRecipe && recipe != null) {
            // 1. Precompute 256-entry RGB Tone LUTs (Whites + Blacks + Dehaze + Parametric + Point Curves)
            val lutR = buildChannelLut(recipe, recipe.safeToneCurveRed())
            val lutG = buildChannelLut(recipe, recipe.safeToneCurveGreen())
            val lutB = buildChannelLut(recipe, recipe.safeToneCurveBlue())

            val useHsl = recipe.hasHslAdjustments()
            val useGrade = recipe.hasColorGrading()
            val vibrance = recipe.vibrance / 100f
            val dehazeSat = (recipe.dehaze / 100f) * 0.22f

            // Precompute Color Grading unit tint vectors
            val sRad = Math.toRadians(recipe.gradeShadowHue.toDouble())
            val mRad = Math.toRadians(recipe.gradeMidtoneHue.toDouble())
            val hRad = Math.toRadians(recipe.gradeHighlightHue.toDouble())
            val gRad = Math.toRadians(recipe.gradeGlobalHue.toDouble())

            val sRgb = hueToTintRgb(sRad)
            val mRgb = hueToTintRgb(mRad)
            val hRgb = hueToTintRgb(hRad)
            val gRgb = hueToTintRgb(gRad)

            val balanceShift = (recipe.gradeBalance / 100f) * 0.25f
            val blendSpread = 0.22f + (recipe.gradeBlending / 100f) * 0.35f

            // 2. Per-pixel fast pass: Tone LUT -> Vibrance -> HSL Color Mixer -> Color Grading
            val hslOut = FloatArray(3)
            for (i in pixels.indices) {
                val c = pixels[i]
                val a = (c ushr 24) and 0xFF
                var r = lutR[(c ushr 16) and 0xFF]
                var g = lutG[(c ushr 8) and 0xFF]
                var b = lutB[c and 0xFF]

                // Perceptual Vibrance + Dehaze saturation boost (protects skin & already-saturated colors)
                val totalVib = vibrance + dehazeSat
                if (abs(totalVib) > 0.005f) {
                    val rf = r / 255f
                    val gf = g / 255f
                    val bf = b / 255f
                    val maxC = max(rf, max(gf, bf))
                    val minC = min(rf, min(gf, bf))
                    val sat = if (maxC > 0f) (maxC - minC) / maxC else 0f
                    val avg = (rf + gf + bf) / 3f
                    val amt = totalVib * (1f - sat) * 0.65f
                    r = ((rf + (rf - avg) * amt) * 255f).roundToInt().coerceIn(0, 255)
                    g = ((gf + (gf - avg) * amt) * 255f).roundToInt().coerceIn(0, 255)
                    b = ((bf + (bf - avg) * amt) * 255f).roundToInt().coerceIn(0, 255)
                }

                // Color Mixer (8-band HSL)
                if (useHsl) {
                    rgbToHsl(r, g, b, hslOut)
                    val hueDeg = hslOut[0]
                    var satVal = hslOut[1]
                    var lumVal = hslOut[2]

                    if (satVal > 0.02f) {
                        var dHue = 0f
                        var dSat = 0f
                        var dLum = 0f
                        for (band in 0 until 8) {
                            val weight = hueBandWeight(hueDeg, band)
                            if (weight > 0.001f) {
                                dHue += weight * (recipe.safeHslHue().getOrElse(band) { 0f } * 0.30f) // max +-30 deg
                                dSat += weight * (recipe.safeHslSat().getOrElse(band) { 0f } / 100f)
                                dLum += weight * (recipe.safeHslLum().getOrElse(band) { 0f } / 100f)
                            }
                        }
                        val newHue = ((hueDeg + dHue) % 360f + 360f) % 360f
                        satVal = (satVal * (1f + dSat * 0.85f)).coerceIn(0f, 1f)
                        // Luminance scales proportionally with pixel saturation so neutral grays don't shift
                        val lumShift = dLum * 0.28f * min(1f, satVal * 2.5f)
                        lumVal = (lumVal + lumShift).coerceIn(0f, 1f)

                        val packed = hslToRgb(newHue, satVal, lumVal)
                        r = (packed ushr 16) and 0xFF
                        g = (packed ushr 8) and 0xFF
                        b = packed and 0xFF
                    }
                }

                // 3-Way Color Grading + Global Wheel
                if (useGrade) {
                    val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                    val shiftedLum = (lum + balanceShift).coerceIn(0f, 1f)

                    val shadowW = ((0.5f - shiftedLum) / blendSpread).coerceIn(0f, 1f)
                    val highW = ((shiftedLum - 0.5f) / blendSpread).coerceIn(0f, 1f)
                    val midW = (1f - abs(shiftedLum - 0.5f) * 2f).coerceIn(0f, 1f)

                    val sStr = (recipe.gradeShadowSat / 100f) * 42f * shadowW
                    val mStr = (recipe.gradeMidtoneSat / 100f) * 38f * midW
                    val hStr = (recipe.gradeHighlightSat / 100f) * 42f * highW
                    val gStr = (recipe.gradeGlobalSat / 100f) * 32f

                    val lumOffset =
                        (recipe.gradeShadowLum / 100f) * 28f * shadowW +
                        (recipe.gradeMidtoneLum / 100f) * 24f * midW +
                        (recipe.gradeHighlightLum / 100f) * 28f * highW +
                        (recipe.gradeGlobalLum / 100f) * 22f

                    val nr = r + sRgb[0] * sStr + mRgb[0] * mStr + hRgb[0] * hStr + gRgb[0] * gStr + lumOffset
                    val ng = g + sRgb[1] * sStr + mRgb[1] * mStr + hRgb[1] * hStr + gRgb[1] * gStr + lumOffset
                    val nb = b + sRgb[2] * sStr + mRgb[2] * mStr + hRgb[2] * hStr + gRgb[2] * gStr + lumOffset

                    r = nr.roundToInt().coerceIn(0, 255)
                    g = ng.roundToInt().coerceIn(0, 255)
                    b = nb.roundToInt().coerceIn(0, 255)
                }

                pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }

            // 3. Presence: Clarity (midtone local contrast) & Texture (fine detail) via fast separable blur
            if (abs(recipe.clarity) > 1f || abs(recipe.texture) > 1f) {
                applyPresenceLocalContrast(pixels, w, h, recipe.clarity, recipe.texture)
            }
        }

        // 4. Cerahkan Wajah (0-100%)
        if (hasFace) {
            applyFaceBrightenInPlace(pixels, params.faceBrighten)
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    /**
     * Builds a 256-entry lookup table combining Whites, Blacks, Dehaze tone curve,
     * Parametric Tone Curve, Master RGB Point Curve, and individual R/G/B Point Curve.
     */
    fun buildChannelLut(recipe: LightroomRecipe, channelCurve: List<CurvePoint>): IntArray {
        val masterCurveLut = if (recipe.safeToneCurveRgb().size >= 2) {
            buildMonotoneSplineLut(recipe.safeToneCurveRgb())
        } else null

        val chanCurveLut = if (channelCurve.size >= 2) {
            buildMonotoneSplineLut(channelCurve)
        } else null

        val whites = recipe.whites / 100f
        val blacks = recipe.blacks / 100f
        val dehaze = recipe.dehaze / 100f
        val pShadow = recipe.parametricShadows / 100f
        val pDark = recipe.parametricDarks / 100f
        val pLight = recipe.parametricLights / 100f
        val pHigh = recipe.parametricHighlights / 100f

        val lut = IntArray(256)
        for (i in 0..255) {
            var v = i / 255f

            // Blacks (affects lower ~35% smoothly) & Whites (affects upper ~35% smoothly)
            if (blacks != 0f) {
                val wBlack = (1f - v).pow(2.4f)
                v += blacks * 0.18f * wBlack
            }
            if (whites != 0f) {
                val wWhite = v.pow(2.4f)
                v += whites * 0.18f * wWhite
            }

            // Dehaze (darkens haze floor & adds S-curve punch)
            if (dehaze != 0f) {
                v -= dehaze * 0.08f * (1f - v)
                val centered = v - 0.5f
                v = 0.5f + centered * (1f + dehaze * 0.25f)
            }

            // Parametric Tone Curve (4 smooth Gaussian-like bands)
            if (pShadow != 0f || pDark != 0f || pLight != 0f || pHigh != 0f) {
                val wS = gaussian(v, 0.12f, 0.18f)
                val wD = gaussian(v, 0.36f, 0.20f)
                val wL = gaussian(v, 0.64f, 0.20f)
                val wH = gaussian(v, 0.88f, 0.18f)
                v += (pShadow * wS + pDark * wD + pLight * wL + pHigh * wH) * 0.16f
            }

            var idx = (v.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
            if (masterCurveLut != null) idx = masterCurveLut[idx]
            if (chanCurveLut != null) idx = chanCurveLut[idx]
            lut[i] = idx
        }
        return lut
    }

    /**
     * Fritsch-Carlson Monotone Cubic Hermite Spline — matches Adobe Lightroom Tone Curve interpolation
     * without unnatural overshoot.
     */
    fun buildMonotoneSplineLut(rawPoints: List<CurvePoint>): IntArray {
        val pts = rawPoints.sortedBy { it.x }.distinctBy { it.x.roundToInt() }
        val n = pts.size
        val lut = IntArray(256)
        if (n < 2) {
            for (i in 0..255) lut[i] = i
            return lut
        }

        val xs = FloatArray(n) { pts[it].x }
        val ys = FloatArray(n) { pts[it].y }
        val ds = FloatArray(n - 1)
        val ms = FloatArray(n)

        for (i in 0 until n - 1) {
            val dx = (xs[i + 1] - xs[i]).coerceAtLeast(0.001f)
            ds[i] = (ys[i + 1] - ys[i]) / dx
        }
        ms[0] = ds[0]
        ms[n - 1] = ds[n - 2]
        for (i in 1 until n - 1) {
            ms[i] = if (ds[i - 1] * ds[i] <= 0f) 0f else (ds[i - 1] + ds[i]) * 0.5f
        }
        for (i in 0 until n - 1) {
            if (abs(ds[i]) < 1e-5f) {
                ms[i] = 0f
                ms[i + 1] = 0f
            } else {
                val a = ms[i] / ds[i]
                val b = ms[i + 1] / ds[i]
                val s = a * a + b * b
                if (s > 9f) {
                    val tau = 3f / kotlin.math.sqrt(s)
                    ms[i] = tau * a * ds[i]
                    ms[i + 1] = tau * b * ds[i]
                }
            }
        }

        for (xInt in 0..255) {
            val x = xInt.toFloat()
            val yVal = when {
                x <= xs[0] -> ys[0]
                x >= xs[n - 1] -> ys[n - 1]
                else -> {
                    var seg = 0
                    while (seg < n - 2 && x > xs[seg + 1]) seg++
                    val h = (xs[seg + 1] - xs[seg]).coerceAtLeast(0.001f)
                    val t = ((x - xs[seg]) / h).coerceIn(0f, 1f)
                    val t2 = t * t
                    val t3 = t2 * t
                    val h00 = 2f * t3 - 3f * t2 + 1f
                    val h10 = t3 - 2f * t2 + t
                    val h01 = -2f * t3 + 3f * t2
                    val h11 = t3 - t2
                    h00 * ys[seg] + h10 * h * ms[seg] + h01 * ys[seg + 1] + h11 * h * ms[seg + 1]
                }
            }
            lut[xInt] = yVal.roundToInt().coerceIn(0, 255)
        }
        return lut
    }

    private fun applyPresenceLocalContrast(
        pixels: IntArray,
        w: Int,
        h: Int,
        clarity: Float,
        texture: Float
    ) {
        val strength = (clarity * 0.0045f) + (texture * 0.0032f)
        if (abs(strength) < 0.005f || w < 8 || h < 8) return

        // Fast 1D separable box blur of luminance (radius scales slightly with image size)
        val radius = if (abs(clarity) >= abs(texture)) max(2, min(w, h) / 140) else max(1, min(w, h) / 300)
        val lum = FloatArray(w * h)
        for (i in pixels.indices) {
            val c = pixels[i]
            lum[i] = 0.299f * ((c ushr 16) and 0xFF) +
                0.587f * ((c ushr 8) and 0xFF) +
                0.114f * (c and 0xFF)
        }

        val temp = FloatArray(w * h)
        val blurred = FloatArray(w * h)
        val window = (radius * 2 + 1).toFloat()

        // Horizontal pass
        for (y in 0 until h) {
            val row = y * w
            var sum = 0f
            for (k in -radius..radius) {
                sum += lum[row + k.coerceIn(0, w - 1)]
            }
            for (x in 0 until w) {
                temp[row + x] = sum / window
                val addIdx = (x + radius + 1).coerceAtMost(w - 1)
                val subIdx = (x - radius).coerceAtLeast(0)
                sum += lum[row + addIdx] - lum[row + subIdx]
            }
        }
        // Vertical pass
        for (x in 0 until w) {
            var sum = 0f
            for (k in -radius..radius) {
                sum += temp[k.coerceIn(0, h - 1) * w + x]
            }
            for (y in 0 until h) {
                blurred[y * w + x] = sum / window
                val addIdx = (y + radius + 1).coerceAtMost(h - 1)
                val subIdx = (y - radius).coerceAtLeast(0)
                sum += temp[addIdx * w + x] - temp[subIdx * w + x]
            }
        }

        // Apply midtone-weighted unsharp mask
        for (i in pixels.indices) {
            val detail = lum[i] - blurred[i]
            val normLum = lum[i] / 255f
            val midtoneMask = 4f * normLum * (1f - normLum) // Peaks at midtones, protects pure black/white
            val delta = detail * strength * (0.4f + 0.6f * midtoneMask)
            if (abs(delta) > 0.2f) {
                val c = pixels[i]
                val a = (c ushr 24) and 0xFF
                val r = (((c ushr 16) and 0xFF) + delta).roundToInt().coerceIn(0, 255)
                val g = (((c ushr 8) and 0xFF) + delta).roundToInt().coerceIn(0, 255)
                val b = ((c and 0xFF) + delta).roundToInt().coerceIn(0, 255)
                pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    private fun applyFaceBrightenInPlace(pixels: IntArray, intensityPercent: Float) {
        val strength = (intensityPercent.coerceIn(0f, 100f)) / 100f
        if (strength <= 0.005f) return

        val maxLift = strength * 36f
        val maxGain = 1f + strength * 0.20f

        for (i in pixels.indices) {
            val c = pixels[i]
            val a = (c ushr 24) and 0xFF
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF

            val cb = 128f - 0.168736f * r - 0.331264f * g + 0.5f * b
            val cr = 128f + 0.5f * r - 0.418688f * g - 0.081312f * b

            val cbWeight = smoothBand(cb, 77f, 127f, 12f)
            val crWeight = smoothBand(cr, 133f, 173f, 12f)
            val skinWeight = cbWeight * crWeight

            if (skinWeight > 0.01f) {
                val gain = 1f + (maxGain - 1f) * skinWeight
                val lift = maxLift * skinWeight
                val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                val highlightGuard = (1f - lum * 0.55f).coerceIn(0.25f, 1f)

                val nr = (r * gain + lift * highlightGuard).roundToInt().coerceIn(0, 255)
                val ng = (g * gain + lift * highlightGuard * 0.98f).roundToInt().coerceIn(0, 255)
                val nb = (b * gain + lift * highlightGuard * 0.95f).roundToInt().coerceIn(0, 255)
                pixels[i] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
        }
    }

    private fun hueBandWeight(hueDeg: Float, bandIndex: Int): Float {
        val center = hslCenters[bandIndex]
        val prevCenter = hslCenters[(bandIndex + 7) % 8]
        val nextCenter = hslCenters[(bandIndex + 1) % 8]
        val dist = angularDistance(hueDeg, center)
        val halfSpan = max(angularDistance(center, prevCenter), angularDistance(center, nextCenter))
        if (dist >= halfSpan) return 0f
        return 1f - (dist / halfSpan)
    }

    private fun angularDistance(a: Float, b: Float): Float {
        val diff = abs(a - b) % 360f
        return if (diff > 180f) 360f - diff else diff
    }

    private fun hueToTintRgb(rad: Double): FloatArray {
        val r = cos(rad).toFloat()
        val g = cos(rad - 2.0943951).toFloat() // -120 deg
        val b = cos(rad + 2.0943951).toFloat() // +120 deg
        return floatArrayOf(r, g, b)
    }

    private fun gaussian(x: Float, center: Float, width: Float): Float {
        val d = (x - center) / width
        return kotlin.math.exp((-0.5f * d * d).toDouble()).toFloat()
    }

    private fun smoothBand(v: Float, minV: Float, maxV: Float, feather: Float): Float {
        return when {
            v < minV - feather || v > maxV + feather -> 0f
            v < minV -> (v - (minV - feather)) / feather
            v > maxV -> ((maxV + feather) - v) / feather
            else -> 1f
        }
    }

    private fun rgbToHsl(r: Int, g: Int, b: Int, out: FloatArray) {
        val rf = r / 255f
        val gf = g / 255f
        val bf = b / 255f
        val max = max(rf, max(gf, bf))
        val min = min(rf, min(gf, bf))
        val d = max - min
        val l = (max + min) * 0.5f
        var h = 0f
        val s = if (d < 1e-5f) {
            0f
        } else {
            val sat = if (l > 0.5f) d / (2f - max - min) else d / (max + min)
            h = when (max) {
                rf -> ((gf - bf) / d + (if (gf < bf) 6f else 0f)) * 60f
                gf -> ((bf - rf) / d + 2f) * 60f
                else -> ((rf - gf) / d + 4f) * 60f
            }
            sat
        }
        out[0] = h
        out[1] = s
        out[2] = l
    }

    private fun hslToRgb(h: Float, s: Float, l: Float): Int {
        if (s < 1e-5f) {
            val gray = (l * 255f).roundToInt().coerceIn(0, 255)
            return (gray shl 16) or (gray shl 8) or gray
        }
        val q = if (l < 0.5f) l * (1f + s) else l + s - l * s
        val p = 2f * l - q
        val hk = h / 360f
        val r = (hue2rgb(p, q, hk + 1f / 3f) * 255f).roundToInt().coerceIn(0, 255)
        val g = (hue2rgb(p, q, hk) * 255f).roundToInt().coerceIn(0, 255)
        val b = (hue2rgb(p, q, hk - 1f / 3f) * 255f).roundToInt().coerceIn(0, 255)
        return (r shl 16) or (g shl 8) or b
    }

    private fun hue2rgb(p: Float, q: Float, tIn: Float): Float {
        var t = tIn
        if (t < 0f) t += 1f
        if (t > 1f) t -= 1f
        return when {
            t < 1f / 6f -> p + (q - p) * 6f * t
            t < 1f / 2f -> q
            t < 2f / 3f -> p + (q - p) * (2f / 3f - t) * 6f
            else -> p
        }
    }
}
