/* Finds the public key of an ECDSA signature with libsecp256k1, for KeyRecovery.kt.
 * It handles public data only. */
#include <jni.h>
#include <string.h>
#include <secp256k1.h>
#include <secp256k1_recovery.h>

/* out gets 04 || x || y. Returns false when this candidate does not exist. */
JNIEXPORT jboolean JNICALL
Java_com_corejbh_pocketcorelite_archive_NativeKeys_recover(JNIEnv *env, jclass type, jbyteArray signature, jint id, jbyteArray message, jbyteArray out) {
    unsigned char sig[64], msg[32], key[65];
    size_t size = sizeof(key);
    secp256k1_ecdsa_recoverable_signature parsed;
    secp256k1_pubkey point;
    (void)type;
    if (id < 0 || id > 3 || (*env)->GetArrayLength(env, signature) != 64 || (*env)->GetArrayLength(env, message) != 32 || (*env)->GetArrayLength(env, out) != 65) return JNI_FALSE;
    (*env)->GetByteArrayRegion(env, signature, 0, 64, (jbyte *)sig);
    (*env)->GetByteArrayRegion(env, message, 0, 32, (jbyte *)msg);
    if (!secp256k1_ecdsa_recoverable_signature_parse_compact(secp256k1_context_static, &parsed, sig, id)) return JNI_FALSE;
    if (!secp256k1_ecdsa_recover(secp256k1_context_static, &point, &parsed, msg)) return JNI_FALSE;
    secp256k1_ec_pubkey_serialize(secp256k1_context_static, key, &size, &point, SECP256K1_EC_UNCOMPRESSED);
    (*env)->SetByteArrayRegion(env, out, 0, 65, (const jbyte *)key);
    return JNI_TRUE;
}

/* out gets y for a compressed key. Returns false when x is not on the curve. */
JNIEXPORT jboolean JNICALL
Java_com_corejbh_pocketcorelite_archive_NativeKeys_decompress(JNIEnv *env, jclass type, jbyteArray compressed, jbyteArray out) {
    unsigned char in[33], key[65];
    size_t size = sizeof(key);
    secp256k1_pubkey point;
    (void)type;
    if ((*env)->GetArrayLength(env, compressed) != 33 || (*env)->GetArrayLength(env, out) != 32) return JNI_FALSE;
    (*env)->GetByteArrayRegion(env, compressed, 0, 33, (jbyte *)in);
    if (!secp256k1_ec_pubkey_parse(secp256k1_context_static, &point, in, 33)) return JNI_FALSE;
    secp256k1_ec_pubkey_serialize(secp256k1_context_static, key, &size, &point, SECP256K1_EC_UNCOMPRESSED);
    (*env)->SetByteArrayRegion(env, out, 0, 32, (const jbyte *)(key + 33));
    return JNI_TRUE;
}
