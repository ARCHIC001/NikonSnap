#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>
#include "libde265/de265.h"

#define LOG_TAG "Libde265Jni"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

void copyPlaneToShorts(
    const uint8_t* srcPlane,
    int strideBytes,
    int width,
    int height,
    int bpp,
    jshort* dst
) {
    if (bpp > 8) {
        for (int y = 0; y < height; ++y) {
            const auto* row = reinterpret_cast<const uint16_t*>(
                srcPlane + static_cast<size_t>(y) * strideBytes
            );
            jshort* outRow = dst + static_cast<size_t>(y) * width;
            for (int x = 0; x < width; ++x) {
                outRow[x] = static_cast<jshort>(row[x]);
            }
        }
    } else {
        for (int y = 0; y < height; ++y) {
            const uint8_t* row = srcPlane + static_cast<size_t>(y) * strideBytes;
            jshort* outRow = dst + static_cast<size_t>(y) * width;
            for (int x = 0; x < width; ++x) {
                outRow[x] = static_cast<jshort>(row[x]);
            }
        }
    }
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_dev_nikonsnap_transfer_Libde265Native_nativeCreateContext(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint threads
) {
    de265_decoder_context* ctx = de265_new_decoder();
    if (!ctx) return 0L;
    de265_set_verbosity(0);
    int workerCount = std::max(1, std::min(8, static_cast<int>(threads)));
    de265_error err = de265_start_worker_threads(ctx, workerCount);
    if (err != DE265_OK) {
        LOGE("de265_start_worker_threads failed: %s", de265_get_error_text(err));
    }
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nikonsnap_transfer_Libde265Native_nativeDestroyContext(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong ctxPtr
) {
    if (ctxPtr != 0L) {
        auto* ctx = reinterpret_cast<de265_decoder_context*>(ctxPtr);
        de265_free_decoder(ctx);
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_nikonsnap_transfer_Libde265Native_nativeDecodeTile(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong ctxPtr,
    jbyteArray annexBArray,
    jshortArray yOutArray,
    jshortArray uOutArray,
    jshortArray vOutArray,
    jintArray outMetaArray
) {
    if (ctxPtr == 0L || !annexBArray || !yOutArray || !uOutArray || !vOutArray || !outMetaArray) {
        return JNI_FALSE;
    }
    auto* ctx = reinterpret_cast<de265_decoder_context*>(ctxPtr);
    de265_reset(ctx);

    const jsize dataLen = env->GetArrayLength(annexBArray);
    jbyte* rawBytes = env->GetByteArrayElements(annexBArray, nullptr);
    if (!rawBytes) return JNI_FALSE;

    de265_error pushErr = de265_push_data(ctx, rawBytes, static_cast<int>(dataLen), 0, nullptr);
    env->ReleaseByteArrayElements(annexBArray, rawBytes, JNI_ABORT);
    if (pushErr != DE265_OK && !de265_isOK(pushErr)) {
        LOGE("de265_push_data error: %s", de265_get_error_text(pushErr));
        return JNI_FALSE;
    }
    de265_flush_data(ctx);

    const de265_image* img = nullptr;
    int more = 1;
    while (more) {
        de265_error decErr = de265_decode(ctx, &more);
        img = de265_get_next_picture(ctx);
        if (img != nullptr) break;
        if (decErr != DE265_OK && !de265_isOK(decErr)) {
            LOGE("de265_decode failed: %s", de265_get_error_text(decErr));
            return JNI_FALSE;
        }
    }
    if (!img) {
        LOGE("de265 produced no image for tile");
        return JNI_FALSE;
    }

    const int w = de265_get_image_width(img, 0);
    const int h = de265_get_image_height(img, 0);
    const int cw = de265_get_image_width(img, 1);
    const int ch = de265_get_image_height(img, 1);
    const int bppY = de265_get_bits_per_pixel(img, 0);
    const int bppC = de265_get_bits_per_pixel(img, 1);

    if (w <= 0 || h <= 0 || cw <= 0 || ch <= 0) {
        de265_release_next_picture(ctx);
        return JNI_FALSE;
    }

    const jsize yCap = env->GetArrayLength(yOutArray);
    const jsize uCap = env->GetArrayLength(uOutArray);
    const jsize vCap = env->GetArrayLength(vOutArray);
    const jsize metaCap = env->GetArrayLength(outMetaArray);
    if (metaCap < 5 || yCap < static_cast<jsize>(w) * h ||
        uCap < static_cast<jsize>(cw) * ch || vCap < static_cast<jsize>(cw) * ch) {
        LOGE("Output buffer too small: y=%d/%d u=%d/%d v=%d/%d", yCap, w * h, uCap, cw * ch, vCap, cw * ch);
        de265_release_next_picture(ctx);
        return JNI_FALSE;
    }

    int yStride = 0;
    int uStride = 0;
    int vStride = 0;
    const uint8_t* yPlane = de265_get_image_plane(img, 0, &yStride);
    const uint8_t* uPlane = de265_get_image_plane(img, 1, &uStride);
    const uint8_t* vPlane = de265_get_image_plane(img, 2, &vStride);

    if (!yPlane || !uPlane || !vPlane) {
        de265_release_next_picture(ctx);
        return JNI_FALSE;
    }

    jshort* yDst = env->GetShortArrayElements(yOutArray, nullptr);
    jshort* uDst = env->GetShortArrayElements(uOutArray, nullptr);
    jshort* vDst = env->GetShortArrayElements(vOutArray, nullptr);
    if (yDst && uDst && vDst) {
        copyPlaneToShorts(yPlane, yStride, w, h, bppY, yDst);
        copyPlaneToShorts(uPlane, uStride, cw, ch, bppC, uDst);
        copyPlaneToShorts(vPlane, vStride, cw, ch, bppC, vDst);
    }
    if (yDst) env->ReleaseShortArrayElements(yOutArray, yDst, 0);
    if (uDst) env->ReleaseShortArrayElements(uOutArray, uDst, 0);
    if (vDst) env->ReleaseShortArrayElements(vOutArray, vDst, 0);

    jint meta[5] = {w, h, bppY, cw, ch};
    env->SetIntArrayRegion(outMetaArray, 0, 5, meta);

    de265_release_next_picture(ctx);
    return JNI_TRUE;
}

namespace {

inline float clamp01(float v) {
    return v < 0.0f ? 0.0f : (v > 1.0f ? 1.0f : v);
}

inline uint8_t clampByte(float v) {
    int iv = static_cast<int>(v + 0.5f);
    if (iv < 0) return 0;
    if (iv > 255) return 255;
    return static_cast<uint8_t>(iv);
}

inline void sampleLutTrilinear(
    const float* __restrict lut,
    int maxIdx,
    int rowStride,
    int sliceStride,
    float r,
    float g,
    float b,
    float& outR,
    float& outG,
    float& outB
) {
    const float fMax = static_cast<float>(maxIdx);
    const float rf = clamp01(r) * fMax;
    const float gf = clamp01(g) * fMax;
    const float bf = clamp01(b) * fMax;

    int r0 = static_cast<int>(rf);
    int g0 = static_cast<int>(gf);
    int b0 = static_cast<int>(bf);
    if (r0 > maxIdx) r0 = maxIdx;
    if (g0 > maxIdx) g0 = maxIdx;
    if (b0 > maxIdx) b0 = maxIdx;
    const int r1 = r0 < maxIdx ? r0 + 1 : maxIdx;
    const int g1 = g0 < maxIdx ? g0 + 1 : maxIdx;
    const int b1 = b0 < maxIdx ? b0 + 1 : maxIdx;

    const float dr = rf - static_cast<float>(r0);
    const float dg = gf - static_cast<float>(g0);
    const float db = bf - static_cast<float>(b0);

    const int r0Off = r0 * 3;
    const int r1Off = r1 * 3;
    const int g0Off = g0 * rowStride;
    const int g1Off = g1 * rowStride;
    const int b0Off = b0 * sliceStride;
    const int b1Off = b1 * sliceStride;

    const int i000 = b0Off + g0Off + r0Off;
    const int i100 = b0Off + g0Off + r1Off;
    const int i010 = b0Off + g1Off + r0Off;
    const int i110 = b0Off + g1Off + r1Off;
    const int i001 = b1Off + g0Off + r0Off;
    const int i101 = b1Off + g0Off + r1Off;
    const int i011 = b1Off + g1Off + r0Off;
    const int i111 = b1Off + g1Off + r1Off;

    const float c00R = lut[i000] + (lut[i100] - lut[i000]) * dr;
    const float c10R = lut[i010] + (lut[i110] - lut[i010]) * dr;
    const float c01R = lut[i001] + (lut[i101] - lut[i001]) * dr;
    const float c11R = lut[i011] + (lut[i111] - lut[i011]) * dr;
    const float c0R = c00R + (c10R - c00R) * dg;
    const float c1R = c01R + (c11R - c01R) * dg;
    outR = clamp01(c0R + (c1R - c0R) * db);

    const float c00G = lut[i000 + 1] + (lut[i100 + 1] - lut[i000 + 1]) * dr;
    const float c10G = lut[i010 + 1] + (lut[i110 + 1] - lut[i010 + 1]) * dr;
    const float c01G = lut[i001 + 1] + (lut[i101 + 1] - lut[i001 + 1]) * dr;
    const float c11G = lut[i011 + 1] + (lut[i111 + 1] - lut[i011 + 1]) * dr;
    const float c0G = c00G + (c10G - c00G) * dg;
    const float c1G = c01G + (c11G - c01G) * dg;
    outG = clamp01(c0G + (c1G - c0G) * db);

    const float c00B = lut[i000 + 2] + (lut[i100 + 2] - lut[i000 + 2]) * dr;
    const float c10B = lut[i010 + 2] + (lut[i110 + 2] - lut[i010 + 2]) * dr;
    const float c01B = lut[i001 + 2] + (lut[i101 + 2] - lut[i001 + 2]) * dr;
    const float c11B = lut[i011 + 2] + (lut[i111 + 2] - lut[i011 + 2]) * dr;
    const float c0B = c00B + (c10B - c00B) * dg;
    const float c1B = c01B + (c11B - c01B) * dg;
    outB = clamp01(c0B + (c1B - c0B) * db);
}

struct XSample {
    int x0;
    int x1;
    float wx;
};

template <bool Is10Bit, bool HasLut>
void convertYuvFrame(
    const uint8_t* yPlane, int yStride, int srcW, int srcH,
    const uint8_t* uPlane, int uStride,
    const uint8_t* vPlane, int vStride, int cw, int ch,
    uint8_t* dstY, int dstW, int dstH, bool planarI420,
    float yOffset, float yScale, float cMid, float cScale,
    float crScaleR, float cbScaleG, float crScaleG, float cbScaleB,
    const float* lutPtr, int lutMaxIdx, int lutRowStride, int lutSliceStride
) {
    using SampleT = typename std::conditional<Is10Bit, uint16_t, uint8_t>::type;

    const float scaleX = static_cast<float>(srcW) / static_cast<float>(dstW);
    const float scaleY = static_cast<float>(srcH) / static_cast<float>(dstH);
    const float cScaleX = static_cast<float>(cw) / static_cast<float>(dstW);
    const float cScaleY = static_cast<float>(ch) / static_cast<float>(dstH);

    std::vector<XSample> yxs(dstW);
    std::vector<XSample> cxs(dstW);
    for (int x = 0; x < dstW; ++x) {
        const float fx = std::max(0.0f, std::min(static_cast<float>(srcW - 1), (x + 0.5f) * scaleX - 0.5f));
        const int x0 = std::min(static_cast<int>(fx), srcW - 1);
        yxs[x] = {x0, std::min(x0 + 1, srcW - 1), fx - static_cast<float>(x0)};

        const float cfx = std::max(0.0f, std::min(static_cast<float>(cw - 1), (x + 0.5f) * cScaleX - 0.5f));
        const int cx0 = std::min(static_cast<int>(cfx), cw - 1);
        cxs[x] = {cx0, std::min(cx0 + 1, cw - 1), cfx - static_cast<float>(cx0)};
    }

    const int halfW = dstW / 2;
    const int halfH = dstH / 2;
    const size_t yCount = static_cast<size_t>(dstW) * static_cast<size_t>(dstH);
    const size_t uvCount = static_cast<size_t>(halfW) * static_cast<size_t>(halfH);
    uint8_t* dstU = dstY + yCount;
    uint8_t* dstV = dstU + uvCount;

    for (int by = 0; by < halfH; ++by) {
        const int dy0 = by * 2;
        const int dy1 = dy0 + 1;

        const float fy0 = std::max(0.0f, std::min(static_cast<float>(srcH - 1), (dy0 + 0.5f) * scaleY - 0.5f));
        const float fy1 = std::max(0.0f, std::min(static_cast<float>(srcH - 1), (dy1 + 0.5f) * scaleY - 0.5f));
        const int yRowA0 = std::min(static_cast<int>(fy0), srcH - 1);
        const int yRowA1 = std::min(yRowA0 + 1, srcH - 1);
        const float wyA = fy0 - static_cast<float>(yRowA0);
        const int yRowB0 = std::min(static_cast<int>(fy1), srcH - 1);
        const int yRowB1 = std::min(yRowB0 + 1, srcH - 1);
        const float wyB = fy1 - static_cast<float>(yRowB0);

        const float cfy0 = std::max(0.0f, std::min(static_cast<float>(ch - 1), (dy0 + 0.5f) * cScaleY - 0.5f));
        const float cfy1 = std::max(0.0f, std::min(static_cast<float>(ch - 1), (dy1 + 0.5f) * cScaleY - 0.5f));
        const int cRowA0 = std::min(static_cast<int>(cfy0), ch - 1);
        const int cRowA1 = std::min(cRowA0 + 1, ch - 1);
        const float cwyA = cfy0 - static_cast<float>(cRowA0);
        const int cRowB0 = std::min(static_cast<int>(cfy1), ch - 1);
        const int cRowB1 = std::min(cRowB0 + 1, ch - 1);
        const float cwyB = cfy1 - static_cast<float>(cRowB0);

        const auto* yPtrA0 = reinterpret_cast<const SampleT*>(yPlane + static_cast<size_t>(yRowA0) * yStride);
        const auto* yPtrA1 = reinterpret_cast<const SampleT*>(yPlane + static_cast<size_t>(yRowA1) * yStride);
        const auto* yPtrB0 = reinterpret_cast<const SampleT*>(yPlane + static_cast<size_t>(yRowB0) * yStride);
        const auto* yPtrB1 = reinterpret_cast<const SampleT*>(yPlane + static_cast<size_t>(yRowB1) * yStride);

        const auto* uPtrA0 = reinterpret_cast<const SampleT*>(uPlane + static_cast<size_t>(cRowA0) * uStride);
        const auto* uPtrA1 = reinterpret_cast<const SampleT*>(uPlane + static_cast<size_t>(cRowA1) * uStride);
        const auto* uPtrB0 = reinterpret_cast<const SampleT*>(uPlane + static_cast<size_t>(cRowB0) * uStride);
        const auto* uPtrB1 = reinterpret_cast<const SampleT*>(uPlane + static_cast<size_t>(cRowB1) * uStride);

        const auto* vPtrA0 = reinterpret_cast<const SampleT*>(vPlane + static_cast<size_t>(cRowA0) * vStride);
        const auto* vPtrA1 = reinterpret_cast<const SampleT*>(vPlane + static_cast<size_t>(cRowA1) * vStride);
        const auto* vPtrB0 = reinterpret_cast<const SampleT*>(vPlane + static_cast<size_t>(cRowB0) * vStride);
        const auto* vPtrB1 = reinterpret_cast<const SampleT*>(vPlane + static_cast<size_t>(cRowB1) * vStride);

        uint8_t* yOut0 = dstY + static_cast<size_t>(dy0) * dstW;
        uint8_t* yOut1 = dstY + static_cast<size_t>(dy1) * dstW;

        for (int bx = 0; bx < halfW; ++bx) {
            const int dx0 = bx * 2;
            const int dx1 = dx0 + 1;
            const XSample yx0 = yxs[dx0];
            const XSample yx1 = yxs[dx1];
            const XSample cx0 = cxs[dx0];
            const XSample cx1 = cxs[dx1];

            auto sample4 = [&](const SampleT* p0, const SampleT* p1, const XSample& xs, float wy) -> float {
                const float t = static_cast<float>(p0[xs.x0]) + (static_cast<float>(p0[xs.x1]) - static_cast<float>(p0[xs.x0])) * xs.wx;
                const float b = static_cast<float>(p1[xs.x0]) + (static_cast<float>(p1[xs.x1]) - static_cast<float>(p1[xs.x0])) * xs.wx;
                return t + (b - t) * wy;
            };

            const float yVals[4] = {
                (sample4(yPtrA0, yPtrA1, yx0, wyA) - yOffset) * yScale,
                (sample4(yPtrA0, yPtrA1, yx1, wyA) - yOffset) * yScale,
                (sample4(yPtrB0, yPtrB1, yx0, wyB) - yOffset) * yScale,
                (sample4(yPtrB0, yPtrB1, yx1, wyB) - yOffset) * yScale,
            };
            const float uVals[4] = {
                (sample4(uPtrA0, uPtrA1, cx0, cwyA) - cMid) * cScale,
                (sample4(uPtrA0, uPtrA1, cx1, cwyA) - cMid) * cScale,
                (sample4(uPtrB0, uPtrB1, cx0, cwyB) - cMid) * cScale,
                (sample4(uPtrB0, uPtrB1, cx1, cwyB) - cMid) * cScale,
            };
            const float vVals[4] = {
                (sample4(vPtrA0, vPtrA1, cx0, cwyA) - cMid) * cScale,
                (sample4(vPtrA0, vPtrA1, cx1, cwyA) - cMid) * cScale,
                (sample4(vPtrB0, vPtrB1, cx0, cwyB) - cMid) * cScale,
                (sample4(vPtrB0, vPtrB1, cx1, cwyB) - cMid) * cScale,
            };

            float sumR = 0.0f;
            float sumG = 0.0f;
            float sumB = 0.0f;
            uint8_t yOutBytes[4];

            for (int k = 0; k < 4; ++k) {
                float r = clamp01(yVals[k] + crScaleR * vVals[k]);
                float g = clamp01(yVals[k] + cbScaleG * uVals[k] + crScaleG * vVals[k]);
                float b = clamp01(yVals[k] + cbScaleB * uVals[k]);

                if (HasLut) {
                    float lr, lg, lb;
                    sampleLutTrilinear(lutPtr, lutMaxIdx, lutRowStride, lutSliceStride, r, g, b, lr, lg, lb);
                    r = lr;
                    g = lg;
                    b = lb;
                }

                yOutBytes[k] = clampByte(16.0f + 46.5594f * r + 156.6288f * g + 15.8118f * b);
                sumR += r;
                sumG += g;
                sumB += b;
            }

            yOut0[dx0] = yOutBytes[0];
            yOut0[dx1] = yOutBytes[1];
            yOut1[dx0] = yOutBytes[2];
            yOut1[dx1] = yOutBytes[3];

            const float avgR = sumR * 0.25f;
            const float avgG = sumG * 0.25f;
            const float avgB = sumB * 0.25f;
            const uint8_t uByte = clampByte(128.0f - 25.66415f * avgR - 86.33585f * avgG + 112.0f * avgB);
            const uint8_t vByte = clampByte(128.0f + 112.0f * avgR - 101.73025f * avgG - 10.26975f * avgB);

            const size_t uvIdx = static_cast<size_t>(by) * halfW + bx;
            if (planarI420) {
                dstU[uvIdx] = uByte;
                dstV[uvIdx] = vByte;
            } else {
                dstU[uvIdx * 2] = uByte;
                dstU[uvIdx * 2 + 1] = vByte;
            }
        }
    }
}

} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_nikonsnap_transfer_Libde265Native_nativeVideoPushData(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong ctxPtr,
    jbyteArray annexBArray,
    jint length,
    jlong ptsUs
) {
    if (ctxPtr == 0L || !annexBArray || length <= 0) return JNI_FALSE;
    auto* ctx = reinterpret_cast<de265_decoder_context*>(ctxPtr);
    const jsize arrLen = env->GetArrayLength(annexBArray);
    const int pushLen = std::min(static_cast<int>(arrLen), static_cast<int>(length));
    jbyte* rawBytes = env->GetByteArrayElements(annexBArray, nullptr);
    if (!rawBytes) return JNI_FALSE;

    de265_error err = de265_push_data(ctx, rawBytes, pushLen, static_cast<de265_PTS>(ptsUs), nullptr);
    env->ReleaseByteArrayElements(annexBArray, rawBytes, JNI_ABORT);
    if (err != DE265_OK && !de265_isOK(err)) {
        LOGE("nativeVideoPushData error: %s", de265_get_error_text(err));
        return JNI_FALSE;
    }
    de265_push_end_of_frame(ctx);
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nikonsnap_transfer_Libde265Native_nativeVideoFlush(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong ctxPtr
) {
    if (ctxPtr != 0L) {
        auto* ctx = reinterpret_cast<de265_decoder_context*>(ctxPtr);
        de265_flush_data(ctx);
    }
}

/**
 * Decodes next available picture from persistent stream context, downscales to `(dstW, dstH)`,
 * applies optional 3D LUT in RGB space, and writes BT.709 TV-range 8-bit YUV420 (`I420` or `NV12`).
 * Returns: 1 = frame written, 0 = need more input / EOS, -1 = error.
 */
extern "C" JNIEXPORT jint JNICALL
Java_dev_nikonsnap_transfer_Libde265Native_nativeVideoPollFrameToYuv(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong ctxPtr,
    jbyteArray dstYuvArray,
    jint dstW,
    jint dstH,
    jboolean planarI420,
    jfloatArray lutDataArray,
    jint lutSize,
    jboolean defaultFullRange,
    jboolean defaultBt2020Matrix,
    jlongArray outMetaPts
) {
    if (ctxPtr == 0L || !dstYuvArray || dstW <= 1 || dstH <= 1) return -1;
    auto* ctx = reinterpret_cast<de265_decoder_context*>(ctxPtr);

    const de265_image* img = de265_get_next_picture(ctx);
    if (!img) {
        int more = 1;
        while (more) {
            de265_error err = de265_decode(ctx, &more);
            img = de265_get_next_picture(ctx);
            if (img != nullptr) break;
            if (err == DE265_ERROR_WAITING_FOR_INPUT_DATA || err == DE265_ERROR_IMAGE_BUFFER_FULL) {
                return 0;
            }
            if (err != DE265_OK && !de265_isOK(err)) {
                LOGE("nativeVideoPollFrameToYuv decode error: %s", de265_get_error_text(err));
                return -1;
            }
        }
        if (!img) return 0;
    }

    const int srcW = de265_get_image_width(img, 0);
    const int srcH = de265_get_image_height(img, 0);
    const int cw = de265_get_image_width(img, 1);
    const int ch = de265_get_image_height(img, 1);
    const int bppY = de265_get_bits_per_pixel(img, 0);
    const int bppC = de265_get_bits_per_pixel(img, 1);

    int yStride = 0;
    int uStride = 0;
    int vStride = 0;
    const uint8_t* yPlane = de265_get_image_plane(img, 0, &yStride);
    const uint8_t* uPlane = de265_get_image_plane(img, 1, &uStride);
    const uint8_t* vPlane = de265_get_image_plane(img, 2, &vStride);

    if (!yPlane || !uPlane || !vPlane || srcW <= 0 || srcH <= 0 || cw <= 0 || ch <= 0) {
        de265_release_next_picture(ctx);
        return -1;
    }

    const size_t yCount = static_cast<size_t>(dstW) * static_cast<size_t>(dstH);
    const size_t uvCount = (static_cast<size_t>(dstW) / 2) * (static_cast<size_t>(dstH) / 2);
    const size_t neededBytes = yCount + uvCount * 2;
    if (env->GetArrayLength(dstYuvArray) < static_cast<jsize>(neededBytes)) {
        de265_release_next_picture(ctx);
        return -1;
    }

    const int vuiFullRange = de265_get_image_full_range_flag(img);
    const int vuiMatrix = de265_get_image_matrix_coefficients(img);
    const bool isFullRange = (vuiFullRange == 1) || (defaultFullRange == JNI_TRUE);
    const int matrixCoeff = (vuiMatrix != 2 && vuiMatrix != 0) ? vuiMatrix
        : (defaultBt2020Matrix == JNI_TRUE ? 9 : 1);

    float crScaleR, cbScaleG, crScaleG, cbScaleB;
    if (matrixCoeff == 9) {
        // BT.2020 NCL
        crScaleR = 1.4746f;
        cbScaleG = -0.1645531f;
        crScaleG = -0.5713531f;
        cbScaleB = 1.8814f;
    } else if (matrixCoeff == 5 || matrixCoeff == 6) {
        // BT.601
        crScaleR = 1.402f;
        cbScaleG = -0.344136f;
        crScaleG = -0.714136f;
        cbScaleB = 1.772f;
    } else {
        // BT.709
        crScaleR = 1.5748f;
        cbScaleG = -0.1873243f;
        crScaleG = -0.4681243f;
        cbScaleB = 1.8556f;
    }

    const float yMax = static_cast<float>((1 << bppY) - 1);
    const float yOffset = isFullRange ? 0.0f : (bppY >= 10 ? 64.0f : 16.0f);
    const float yScale = isFullRange ? (1.0f / yMax) : (bppY >= 10 ? (1.0f / 876.0f) : (1.0f / 219.0f));
    const float cMid = static_cast<float>(1 << (bppC - 1));
    const float cMax = static_cast<float>((1 << bppC) - 1);
    const float cScale = isFullRange ? (1.0f / cMax) : (bppC >= 10 ? (1.0f / 896.0f) : (1.0f / 224.0f));

    jfloat* lutPtr = nullptr;
    const bool hasLut = (lutDataArray != nullptr && lutSize >= 2 &&
        env->GetArrayLength(lutDataArray) >= lutSize * lutSize * lutSize * 3);
    if (hasLut) {
        lutPtr = env->GetFloatArrayElements(lutDataArray, nullptr);
    }
    const int lutMaxIdx = lutSize - 1;
    const int lutRowStride = lutSize * 3;
    const int lutSliceStride = lutSize * lutRowStride;

    jbyte* dstRaw = env->GetByteArrayElements(dstYuvArray, nullptr);
    if (!dstRaw) {
        if (lutPtr) env->ReleaseFloatArrayElements(lutDataArray, lutPtr, JNI_ABORT);
        de265_release_next_picture(ctx);
        return -1;
    }

    auto* dstY = reinterpret_cast<uint8_t*>(dstRaw);
    const bool is10Bit = (bppY > 8);
    const bool pI420 = (planarI420 == JNI_TRUE);
    if (is10Bit) {
        if (lutPtr) {
            convertYuvFrame<true, true>(
                yPlane, yStride, srcW, srcH, uPlane, uStride, vPlane, vStride, cw, ch,
                dstY, dstW, dstH, pI420, yOffset, yScale, cMid, cScale,
                crScaleR, cbScaleG, crScaleG, cbScaleB, lutPtr, lutMaxIdx, lutRowStride, lutSliceStride);
        } else {
            convertYuvFrame<true, false>(
                yPlane, yStride, srcW, srcH, uPlane, uStride, vPlane, vStride, cw, ch,
                dstY, dstW, dstH, pI420, yOffset, yScale, cMid, cScale,
                crScaleR, cbScaleG, crScaleG, cbScaleB, nullptr, 0, 0, 0);
        }
    } else {
        if (lutPtr) {
            convertYuvFrame<false, true>(
                yPlane, yStride, srcW, srcH, uPlane, uStride, vPlane, vStride, cw, ch,
                dstY, dstW, dstH, pI420, yOffset, yScale, cMid, cScale,
                crScaleR, cbScaleG, crScaleG, cbScaleB, lutPtr, lutMaxIdx, lutRowStride, lutSliceStride);
        } else {
            convertYuvFrame<false, false>(
                yPlane, yStride, srcW, srcH, uPlane, uStride, vPlane, vStride, cw, ch,
                dstY, dstW, dstH, pI420, yOffset, yScale, cMid, cScale,
                crScaleR, cbScaleG, crScaleG, cbScaleB, nullptr, 0, 0, 0);
        }
    }

    if (outMetaPts && env->GetArrayLength(outMetaPts) >= 1) {
        jlong ptsVal = static_cast<jlong>(de265_get_image_PTS(img));
        env->SetLongArrayRegion(outMetaPts, 0, 1, &ptsVal);
    }

    env->ReleaseByteArrayElements(dstYuvArray, dstRaw, 0);
    if (lutPtr) env->ReleaseFloatArrayElements(lutDataArray, lutPtr, JNI_ABORT);
    de265_release_next_picture(ctx);
    return 1;
}
