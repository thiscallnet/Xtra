#include <android/bitmap.h>
#include <android/imagedecoder.h>
#include <jni.h>
#include <algorithm>
#include <cstdlib>
#include <cstring>
#include <memory>

namespace {
constexpr int kMaxFrames = 128;
constexpr int kMaxSide = 160;
constexpr int kMaxEncoded = 512 * 1024;
constexpr int kMaxPixels = 512 * 1024;

// Build one immutable RGBA texture. The Android decoder owns GIF/WebP blending
// and disposal. Its scratch image must survive intact between successive frames.
__attribute__((availability(android, introduced=31)))
jintArray decode(JNIEnv* env, jbyteArray encoded, jobject bitmap) {
    const auto length = env->GetArrayLength(encoded);
    if (length <= 0 || length > kMaxEncoded) return nullptr;
    std::unique_ptr<jbyte[]> input(new (std::nothrow) jbyte[length]);
    if (!input) return nullptr;
    env->GetByteArrayRegion(encoded, 0, length, input.get());
    if (env->ExceptionCheck()) return nullptr;
    AImageDecoder* decoder = nullptr;
    if (AImageDecoder_createFromBuffer(input.get(), length, &decoder) != ANDROID_IMAGE_DECODER_SUCCESS)
        return nullptr;
    std::unique_ptr<AImageDecoder, decltype(&AImageDecoder_delete)> owner(decoder, AImageDecoder_delete);
    const auto* header = AImageDecoder_getHeaderInfo(decoder);
    const int width = AImageDecoderHeaderInfo_getWidth(header);
    const int height = AImageDecoderHeaderInfo_getHeight(header);
    if (width <= 0 || height <= 0 || width > kMaxSide || height > kMaxSide ||
        !AImageDecoder_isAnimated(decoder) ||
        AImageDecoder_getRepeatCount(decoder) != ANDROID_IMAGE_DECODER_INFINITE ||
        AImageDecoder_setAndroidBitmapFormat(decoder, ANDROID_BITMAP_FORMAT_RGBA_8888) != 0)
        return nullptr;

    // First pass only inspects headers, and bounds both time and memory before allocation.
    jint meta[3 + kMaxFrames] = {width, height};
    std::unique_ptr<AImageDecoderFrameInfo, decltype(&AImageDecoderFrameInfo_delete)>
        frame(AImageDecoderFrameInfo_create(), AImageDecoderFrameInfo_delete);
    if (!frame) return nullptr;
    int count = 0;
    for (;;) {
        if (count == kMaxFrames || AImageDecoder_getFrameInfo(decoder, frame.get()) != 0) return nullptr;
        const int64_t ns = AImageDecoderFrameInfo_getDuration(frame.get());
        // Keep ambiguous GIF delays on Coil's decoder with its own normalization rules.
        if (ns < 20000000 || ns > 60000000000LL || ns % 1000000 != 0) return nullptr;
        meta[3 + count++] = static_cast<jint>(ns / 1000000);
        const int status = AImageDecoder_advanceFrame(decoder);
        if (status == ANDROID_IMAGE_DECODER_FINISHED) break;
        if (status != ANDROID_IMAGE_DECODER_SUCCESS) return nullptr;
    }
    if (count < 2) return nullptr;
    const int columns = std::min(count, 1024 / (width + 2));
    const int sheetWidth = columns * (width + 2);
    const int sheetHeight = ((count + columns - 1) / columns) * (height + 2);
    if (sheetHeight > 2048 || sheetWidth * sheetHeight > kMaxPixels) return nullptr;
    meta[2] = columns;
    if (bitmap) {
        AndroidBitmapInfo info{};
        if (AndroidBitmap_getInfo(env, bitmap, &info) != 0 ||
            info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
            info.width != static_cast<unsigned>(sheetWidth) ||
            info.height != static_cast<unsigned>(sheetHeight) || info.stride < info.width * 4 ||
            AImageDecoder_rewind(decoder) != 0) return nullptr;
        const size_t stride = width * 4;
        std::unique_ptr<uint8_t[]> pixels(new (std::nothrow) uint8_t[stride * height]());
        if (!pixels) return nullptr;
        void* output = nullptr;
        if (AndroidBitmap_lockPixels(env, bitmap, &output) != 0) return nullptr;
        bool valid = true;
        for (int i = 0; i < count; ++i) {
            if ((i > 0 && AImageDecoder_advanceFrame(decoder) != 0) ||
                AImageDecoder_decodeImage(decoder, pixels.get(), stride, stride * height) != 0) {
                valid = false;
                break;
            }
            // Duplicate edge pixels so filtering can never pick up the adjacent frame.
            auto* slot = static_cast<uint8_t*>(output) + (i / columns) * (height + 2) * info.stride
                + (i % columns) * (width + 2) * 4;
            for (int y = 0; y < height + 2; ++y) {
                auto* row = slot + y * info.stride;
                const auto* src = pixels.get() + std::clamp(y - 1, 0, height - 1) * stride;
                std::memcpy(row, src, 4);
                std::memcpy(row + 4, src, stride);
                std::memcpy(row + 4 + stride, src + stride - 4, 4);
            }
        }
        if (AndroidBitmap_unlockPixels(env, bitmap) != 0 || !valid) return nullptr;
    }
    jintArray result = env->NewIntArray(3 + count);
    if (result) env->SetIntArrayRegion(result, 0, 3 + count, meta);
    return result;
}
}  // namespace

extern "C" JNIEXPORT jintArray JNICALL
Java_com_github_andreyasadchy_xtra_ui_chat_v2_assets_NativeEmoteAtlas_unpack(
        JNIEnv* env, jobject, jbyteArray encoded, jobject bitmap) {
    if (!encoded) return nullptr;
    if (__builtin_available(android 31, *)) return decode(env, encoded, bitmap);
    return nullptr;
}
