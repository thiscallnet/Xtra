#include <jni.h>
#include <stdint.h>
#include <string.h>

enum { PACKET = 188, HEADER = 4, BATCH = 176 };

// Leave program tables, PES starts, adaptations, error flags and unrelated tracks
// intact for Media3. Each run is compacted within its original space. No bytes
// from the next run are touched. Validate sync before writing so fallback can
// replay the complete batch unchanged.
JNIEXPORT jint JNICALL
Java_com_github_andreyasadchy_xtra_player_hls_NativeTransport_compactBytes(
        JNIEnv *env, jobject self, jbyteArray input, jint packets, jint video_pid, jbyteArray runs) {
    (void)self;
    if (!input || !runs || packets <= 0 || packets > BATCH ||
        video_pid < 16 || video_pid >= 8191 ||
        (*env)->GetArrayLength(env, input) < packets * PACKET ||
        (*env)->GetArrayLength(env, runs) < packets) return -1;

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
        if (((packet[1] << 8) | packet[2]) != video_pid || (packet[3] & 0xf0) != 0x10) {
            start = -1;
            continue;
        }
        if (start < 0) {
            start = i;
        } else {
            memmove(bytes + start * PACKET + HEADER + (i - start) * (PACKET - HEADER),
                    packet + HEADER, PACKET - HEADER);
            lengths[start] = (jbyte)(i - start + 1);
            ++merged;
        }
    }
    (*env)->ReleasePrimitiveArrayCritical(env, input, bytes, 0);
    (*env)->SetByteArrayRegion(env, runs, 0, packets, lengths);
    return merged;
}
