// JNI bridge between Kotlin (Codec2Native in Codecs.kt) and the Codec 2 C library.
// Built by scripts/build-codec2-android.sh into app/src/main/jniLibs/<abi>/libcodec2jni.so.
// If that library is missing from the APK, the app simply hides the Codec 2 options.

#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "codec2.h"

/* Each mode is guarded, because upstream Codec 2 removes modes from time to time. */
static int mode_from_name(const char *n) {
#ifdef CODEC2_MODE_3200
    if (!strcmp(n, "3200")) return CODEC2_MODE_3200;
#endif
#ifdef CODEC2_MODE_2400
    if (!strcmp(n, "2400")) return CODEC2_MODE_2400;
#endif
#ifdef CODEC2_MODE_1600
    if (!strcmp(n, "1600")) return CODEC2_MODE_1600;
#endif
#ifdef CODEC2_MODE_1400
    if (!strcmp(n, "1400")) return CODEC2_MODE_1400;
#endif
#ifdef CODEC2_MODE_1300
    if (!strcmp(n, "1300")) return CODEC2_MODE_1300;
#endif
#ifdef CODEC2_MODE_1200
    if (!strcmp(n, "1200")) return CODEC2_MODE_1200;
#endif
#ifdef CODEC2_MODE_700C
    if (!strcmp(n, "700C")) return CODEC2_MODE_700C;
#endif
    return -1;
}

JNIEXPORT jlong JNICALL
Java_io_github_jpeg91_blota_Codec2Native_create(JNIEnv *env, jclass cls, jstring jmode) {
    const char *m = (*env)->GetStringUTFChars(env, jmode, NULL);
    int mode = mode_from_name(m);
    (*env)->ReleaseStringUTFChars(env, jmode, m);
    if (mode < 0) return 0;
    struct CODEC2 *c = codec2_create(mode);
    return (jlong)(intptr_t)c;
}

JNIEXPORT jint JNICALL
Java_io_github_jpeg91_blota_Codec2Native_samplesPerFrame(JNIEnv *env, jclass cls, jlong h) {
    return codec2_samples_per_frame((struct CODEC2 *)(intptr_t)h);
}

JNIEXPORT jint JNICALL
Java_io_github_jpeg91_blota_Codec2Native_bitsPerFrame(JNIEnv *env, jclass cls, jlong h) {
    return codec2_bits_per_frame((struct CODEC2 *)(intptr_t)h);
}

JNIEXPORT jbyteArray JNICALL
Java_io_github_jpeg91_blota_Codec2Native_encode(JNIEnv *env, jclass cls, jlong h, jshortArray pcm, jint offset) {
    struct CODEC2 *c = (struct CODEC2 *)(intptr_t)h;
    int n = codec2_samples_per_frame(c);
    int nbytes = codec2_bytes_per_frame(c);
    short *speech = (short *)malloc(sizeof(short) * n);
    unsigned char *bits = (unsigned char *)calloc(nbytes, 1);
    (*env)->GetShortArrayRegion(env, pcm, offset, n, speech);
    codec2_encode(c, bits, speech);
    jbyteArray out = (*env)->NewByteArray(env, nbytes);
    (*env)->SetByteArrayRegion(env, out, 0, nbytes, (const jbyte *)bits);
    free(speech);
    free(bits);
    return out;
}

JNIEXPORT jshortArray JNICALL
Java_io_github_jpeg91_blota_Codec2Native_decode(JNIEnv *env, jclass cls, jlong h, jbyteArray jbits) {
    struct CODEC2 *c = (struct CODEC2 *)(intptr_t)h;
    int n = codec2_samples_per_frame(c);
    int nbytes = codec2_bytes_per_frame(c);
    int have = (*env)->GetArrayLength(env, jbits);
    if (have > nbytes) have = nbytes;
    short *speech = (short *)malloc(sizeof(short) * n);
    unsigned char *bits = (unsigned char *)calloc(nbytes, 1);
    (*env)->GetByteArrayRegion(env, jbits, 0, have, (jbyte *)bits);
    codec2_decode(c, speech, bits);
    jshortArray out = (*env)->NewShortArray(env, n);
    (*env)->SetShortArrayRegion(env, out, 0, n, speech);
    free(speech);
    free(bits);
    return out;
}

JNIEXPORT void JNICALL
Java_io_github_jpeg91_blota_Codec2Native_destroy(JNIEnv *env, jclass cls, jlong h) {
    if (h != 0) codec2_destroy((struct CODEC2 *)(intptr_t)h);
}