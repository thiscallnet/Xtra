#include <jni.h>
#include <stdint.h>
#include <string.h>

enum { PACKET = 188, HEADER = 4, BATCH = 176 };

// Leave program tables, error flags and unrelated tracks
// intact for Media3. Each run is compacted within its original space. No bytes
// from the next run are touched. Validate sync before writing so fallback can
// replay the complete batch unchanged.
JNIEXPORT jint JNICALL
Java_com_github_andreyasadchy_xtra_player_hls_NativeTransport_compactBytes(
        JNIEnv *env, jobject self, jbyteArray input, jint packets, jint video_pid, jbyteArray runs,
        jboolean direct_pes) {
    (void)self;
    if (!input || !runs || packets <= 0 || packets > BATCH ||
        video_pid < 16 || video_pid >= 8191 ||
        (*env)->GetArrayLength(env, input) < packets * PACKET ||
        (*env)->GetArrayLength(env, runs) < packets ||
        (*env)->IsSameObject(env, input, runs)) return -1;

    jbyte lengths[BATCH] = {0};
    uint8_t *bytes = (*env)->GetPrimitiveArrayCritical(env, input, NULL);
    if (!bytes) return -1;
    for (int i = 0; i < packets; ++i) {
        if (bytes[i * PACKET] != 0x47) {
            (*env)->ReleasePrimitiveArrayCritical(env, input, bytes, JNI_ABORT);
            return -1;
        }
    }

    int start = -1;
    int merged = 0;
    for (int i = 0; i < packets; ++i) {
        uint8_t *packet = bytes + i * PACKET;
        const int pes_start = direct_pes && (packet[1] & 0x40);
        const int header = (packet[1] << 8) | packet[2];
        const int control = packet[3] & 0xf0;
        // A PES often starts with a PCR. Keep that whole header intact and
        // merge only plain continuation packets behind it. Leave discontinuities,
        // empty payloads and malformed adaptation fields to the stock reader.
        const int adapted_start = pes_start && control == 0x30 && packet[4] > 0 &&
                packet[4] <= 182 && !(packet[5] & 0x80);
        if (header != (video_pid | (pes_start ? 0x4000 : 0)) || (control != 0x10 && !adapted_start)) {
            start = -1;
            continue;
        }
        // Keep the first header (including PUSI) in place. Never append a
        // new PES to the previous run. A singleton still avoids a TS copy.
        if (start < 0 || pes_start) {
            start = i;
            if (direct_pes) lengths[start] = 1;
        } else {
            uint8_t *dst = bytes + start * PACKET + HEADER + (i - start) * (PACKET - HEADER);
            const uint8_t *src = packet + HEADER;
            // Media3 uses the byte before a 00 00 01 prefix to distinguish
            // a four-byte start code. Retain the original consume boundary
            // when the prefix or its NAL header straddles two TS payloads.
            if ((src[0] == 0 && src[1] == 0 && src[2] == 1) ||
                (dst[-1] == 0 && src[0] == 0 && src[1] == 1) ||
                (dst[-2] == 0 && dst[-1] == 0 && src[0] == 1) ||
                (dst[-3] == 0 && dst[-2] == 0 && dst[-1] == 1)) {
                start = i;
                if (direct_pes) lengths[start] = 1;
                continue;
            }
            memmove(dst, src, PACKET - HEADER);
            lengths[start] = (jbyte)(i - start + 1);
            ++merged;
        }
    }
    (*env)->ReleasePrimitiveArrayCritical(env, input, bytes, 0);
    (*env)->SetByteArrayRegion(env, runs, 0, packets, lengths);
    return merged;
}
