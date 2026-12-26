/*
 * douniu_core.c - license signature core.
 *
 * Self-contained P-256 ECDSA verification + SHA-256. No OpenSSL, no JCA.
 * The trusted public point is kept only here (xor-obfuscated in guard_data.h);
 * the java side never sees it on the fast path.
 *
 * NOTE: the functions named verifyNative()/licenseCheck() belong to the
 * activation state machine (trial / grant / revoke). They are intentionally
 * kept for the license console protocol v3; do not remove them.
 */

#include <stdint.h>
#include <stddef.h>
#include <string.h>

#ifdef DN_TEST
#include <stdio.h>
#else
#include <jni.h>
#endif

#include "guard_data.h"

/* ------------------------------------------------------------------ */
/* big integers: 256-bit, 8 x 32-bit limbs, little endian             */
/* ------------------------------------------------------------------ */

typedef struct {
    uint32_t v[8];
} u256;

static const u256 MOD_P = {{0xFFFFFFFFu, 0xFFFFFFFFu, 0xFFFFFFFFu, 0x00000000u,
                            0x00000000u, 0x00000000u, 0x00000001u, 0xFFFFFFFFu}};

static const u256 MOD_N = {{0xFC632551u, 0xF3B9CAC2u, 0xA7179E84u, 0xBCE6FAADu,
                            0xFFFFFFFFu, 0xFFFFFFFFu, 0x00000000u, 0xFFFFFFFFu}};

static const u256 CURVE_B = {{0x27D2604Bu, 0x3BCE3C3Eu, 0xCC53B0F6u, 0x651D06B0u,
                              0x769886BCu, 0xB3EBBD55u, 0xAA3A93E7u, 0x5AC635D8u}};

static const u256 CURVE_GX = {{0xD898C296u, 0xF4A13945u, 0x2DEB33A0u, 0x77037D81u,
                               0x63A440F2u, 0xF8BCE6E5u, 0xE12C4247u, 0x6B17D1F2u}};

static const u256 CURVE_GY = {{0x37BF51F5u, 0xCBB64068u, 0x6B315ECEu, 0x2BCE3357u,
                               0x7C0F9E16u, 0x8EE7EB4Au, 0xFE1A7F9Bu, 0x4FE342E2u}};

static int u256_cmp(const u256 *a, const u256 *b) {
    int i;
    for (i = 7; i >= 0; i--) {
        if (a->v[i] != b->v[i]) {
            return a->v[i] > b->v[i] ? 1 : -1;
        }
    }
    return 0;
}

static int u256_is_zero(const u256 *a) {
    uint32_t x = 0;
    int i;
    for (i = 0; i < 8; i++) {
        x |= a->v[i];
    }
    return x == 0;
}

static uint32_t u256_add_raw(const u256 *a, const u256 *b, u256 *r) {
    uint64_t c = 0;
    int i;
    for (i = 0; i < 8; i++) {
        c += (uint64_t)a->v[i] + b->v[i];
        r->v[i] = (uint32_t)c;
        c >>= 32;
    }
    return (uint32_t)c;
}

/* returns borrow (0 or 1) */
static uint32_t u256_sub_raw(const u256 *a, const u256 *b, u256 *r) {
    uint64_t borrow = 0;
    int i;
    for (i = 0; i < 8; i++) {
        uint64_t d = (uint64_t)a->v[i] - b->v[i] - borrow;
        r->v[i] = (uint32_t)d;
        borrow = (d >> 63) & 1u;
    }
    return (uint32_t)borrow;
}

static void mod_add(const u256 *a, const u256 *b, const u256 *m, u256 *r) {
    u256 t;
    uint32_t carry = u256_add_raw(a, b, &t);
    if (carry || u256_cmp(&t, m) >= 0) {
        u256 s;
        u256_sub_raw(&t, m, &s);
        *r = s;
    } else {
        *r = t;
    }
}

static void mod_sub(const u256 *a, const u256 *b, const u256 *m, u256 *r) {
    u256 t;
    uint32_t borrow = u256_sub_raw(a, b, &t);
    if (borrow) {
        u256 s;
        u256_add_raw(&t, m, &s);
        *r = s;
    } else {
        *r = t;
    }
}

static void mul_full(const u256 *a, const u256 *b, uint32_t t[16]) {
    int i, j;
    memset(t, 0, 16 * sizeof(uint32_t));
    for (i = 0; i < 8; i++) {
        uint64_t carry = 0;
        uint64_t ai = a->v[i];
        for (j = 0; j < 8; j++) {
            uint64_t cur = ai * (uint64_t)b->v[j] + t[i + j] + carry;
            t[i + j] = (uint32_t)cur;
            carry = cur >> 32;
        }
        t[i + 8] = (uint32_t)carry;
    }
}

static void reduce512(const uint32_t t[16], const u256 *m, u256 *r) {
    u256 rem;
    int bit, i;
    memset(&rem, 0, sizeof(rem));
    for (bit = 511; bit >= 0; bit--) {
        uint32_t in = (t[bit >> 5] >> (bit & 31)) & 1u;
        uint32_t carry = in;
        for (i = 0; i < 8; i++) {
            uint32_t old = rem.v[i];
            uint32_t nv = (old << 1) | carry;
            carry = old >> 31;
            rem.v[i] = nv;
        }
        if (carry || u256_cmp(&rem, m) >= 0) {
            u256 tmp;
            u256_sub_raw(&rem, m, &tmp);
            rem = tmp;
        }
    }
    *r = rem;
}

static void mod_mul(const u256 *a, const u256 *b, const u256 *m, u256 *r) {
    uint32_t t[16];
    mul_full(a, b, t);
    reduce512(t, m, r);
}

/* r = a^(m-2) mod m; m must be prime (p or n) */
static void mod_inv(const u256 *a, const u256 *m, u256 *r) {
    u256 e = *m;
    u256 acc;
    int i, bit, top;
    uint64_t borrow = 2;
    for (i = 0; i < 8 && borrow; i++) {
        uint64_t d = (uint64_t)e.v[i] - borrow;
        e.v[i] = (uint32_t)d;
        borrow = (d >> 63) & 1u;
    }
    memset(&acc, 0, sizeof(acc));
    acc.v[0] = 1;
    top = 255;
    while (top > 0 && !((e.v[top >> 5] >> (top & 31)) & 1u)) {
        top--;
    }
    for (bit = top; bit >= 0; bit--) {
        mod_mul(&acc, &acc, m, &acc);
        if ((e.v[bit >> 5] >> (bit & 31)) & 1u) {
            mod_mul(&acc, a, m, &acc);
        }
    }
    *r = acc;
}

/* big-endian bytes -> u256, allows leading zeros, rejects > 32 significant bytes */
static int be_to_u256(const uint8_t *b, size_t n, u256 *out) {
    size_t i;
    memset(out, 0, sizeof(*out));
    while (n > 0 && *b == 0) {
        b++;
        n--;
    }
    if (n > 32) {
        return 0;
    }
    for (i = 0; i < n; i++) {
        size_t pos = n - 1 - i; /* byte index from LSB */
        out->v[pos >> 2] |= ((uint32_t)b[i]) << ((pos & 3) * 8);
    }
    return 1;
}

/* ------------------------------------------------------------------ */
/* SHA-256                                                            */
/* ------------------------------------------------------------------ */

static const uint32_t K256[64] = {
    0x428a2f98u, 0x71374491u, 0xb5c0fbcfu, 0xe9b5dba5u, 0x3956c25bu, 0x59f111f1u, 0x923f82a4u, 0xab1c5ed5u,
    0xd807aa98u, 0x12835b01u, 0x243185beu, 0x550c7dc3u, 0x72be5d74u, 0x80deb1feu, 0x9bdc06a7u, 0xc19bf174u,
    0xe49b69c1u, 0xefbe4786u, 0x0fc19dc6u, 0x240ca1ccu, 0x2de92c6fu, 0x4a7484aau, 0x5cb0a9dcu, 0x76f988dau,
    0x983e5152u, 0xa831c66du, 0xb00327c8u, 0xbf597fc7u, 0xc6e00bf3u, 0xd5a79147u, 0x06ca6351u, 0x14292967u,
    0x27b70a85u, 0x2e1b2138u, 0x4d2c6dfcu, 0x53380d13u, 0x650a7354u, 0x766a0abbu, 0x81c2c92eu, 0x92722c85u,
    0xa2bfe8a1u, 0xa81a664bu, 0xc24b8b70u, 0xc76c51a3u, 0xd192e819u, 0xd6990624u, 0xf40e3585u, 0x106aa070u,
    0x19a4c116u, 0x1e376c08u, 0x2748774cu, 0x34b0bcb5u, 0x391c0cb3u, 0x4ed8aa4au, 0x5b9cca4fu, 0x682e6ff3u,
    0x748f82eeu, 0x78a5636fu, 0x84c87814u, 0x8cc70208u, 0x90befffau, 0xa4506cebu, 0xbef9a3f7u, 0xc67178f2u};

static uint32_t rotr32(uint32_t x, int n) {
    return (x >> n) | (x << (32 - n));
}

static void sha256_block(uint32_t h[8], const uint8_t p[64]) {
    uint32_t w[64];
    uint32_t a, b, c, d, e, f, g, hh;
    int i;
    for (i = 0; i < 16; i++) {
        w[i] = ((uint32_t)p[i * 4] << 24) | ((uint32_t)p[i * 4 + 1] << 16) |
               ((uint32_t)p[i * 4 + 2] << 8) | (uint32_t)p[i * 4 + 3];
    }
    for (i = 16; i < 64; i++) {
        uint32_t s0 = rotr32(w[i - 15], 7) ^ rotr32(w[i - 15], 18) ^ (w[i - 15] >> 3);
        uint32_t s1 = rotr32(w[i - 2], 17) ^ rotr32(w[i - 2], 19) ^ (w[i - 2] >> 10);
        w[i] = w[i - 16] + s0 + w[i - 7] + s1;
    }
    a = h[0]; b = h[1]; c = h[2]; d = h[3];
    e = h[4]; f = h[5]; g = h[6]; hh = h[7];
    for (i = 0; i < 64; i++) {
        uint32_t S1 = rotr32(e, 6) ^ rotr32(e, 11) ^ rotr32(e, 25);
        uint32_t ch = (e & f) ^ ((~e) & g);
        uint32_t t1 = hh + S1 + ch + K256[i] + w[i];
        uint32_t S0 = rotr32(a, 2) ^ rotr32(a, 13) ^ rotr32(a, 22);
        uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
        uint32_t t2 = S0 + maj;
        hh = g; g = f; f = e; e = d + t1;
        d = c; c = b; b = a; a = t1 + t2;
    }
    h[0] += a; h[1] += b; h[2] += c; h[3] += d;
    h[4] += e; h[5] += f; h[6] += g; h[7] += hh;
}

static void sha256(const uint8_t *msg, size_t len, uint8_t out[32]) {
    uint32_t h[8] = {0x6a09e667u, 0xbb67ae85u, 0x3c6ef372u, 0xa54ff53au,
                     0x510e527fu, 0x9b05688cu, 0x1f83d9abu, 0x5be0cd19u};
    uint8_t blk[64];
    size_t off = 0, n;
    uint64_t bits = (uint64_t)len * 8u;
    int i;
    while (len - off >= 64) {
        sha256_block(h, msg + off);
        off += 64;
    }
    n = len - off;
    memset(blk, 0, sizeof(blk));
    if (n) {
        memcpy(blk, msg + off, n);
    }
    blk[n] = 0x80;
    if (n >= 56) {
        sha256_block(h, blk);
        memset(blk, 0, sizeof(blk));
    }
    for (i = 0; i < 8; i++) {
        blk[63 - i] = (uint8_t)(bits >> (i * 8));
    }
    sha256_block(h, blk);
    for (i = 0; i < 8; i++) {
        out[i * 4] = (uint8_t)(h[i] >> 24);
        out[i * 4 + 1] = (uint8_t)(h[i] >> 16);
        out[i * 4 + 2] = (uint8_t)(h[i] >> 8);
        out[i * 4 + 3] = (uint8_t)h[i];
    }
}

/* ------------------------------------------------------------------ */
/* P-256 point arithmetic (Jacobian coordinates, mod p)               */
/* ------------------------------------------------------------------ */

typedef struct {
    u256 x, y, z;
    int inf;
} jac;

static void fmul(const u256 *a, const u256 *b, u256 *r) {
    mod_mul(a, b, &MOD_P, r);
}

static void fadd(const u256 *a, const u256 *b, u256 *r) {
    mod_add(a, b, &MOD_P, r);
}

static void fsub(const u256 *a, const u256 *b, u256 *r) {
    mod_sub(a, b, &MOD_P, r);
}

static void fdbl(const u256 *a, u256 *r) {
    mod_add(a, a, &MOD_P, r);
}

static void ftrip(const u256 *a, u256 *r) {
    u256 t;
    fdbl(a, &t);
    fadd(&t, a, r);
}

static void f4(const u256 *a, u256 *r) {
    u256 t;
    fdbl(a, &t);
    fdbl(&t, r);
}

static void f8(const u256 *a, u256 *r) {
    u256 t;
    f4(a, &t);
    fdbl(&t, r);
}

static int on_curve(const u256 *x, const u256 *y) {
    u256 y2, x2, x3, ax, t;
    fmul(y, y, &y2);
    fmul(x, x, &x2);
    fmul(&x2, x, &x3);
    ftrip(x, &ax);
    fsub(&x3, &ax, &t);
    fadd(&t, &CURVE_B, &t);
    return u256_cmp(&y2, &t) == 0;
}

static void jac_dbl(const jac *P, jac *R) {
    u256 delta, gamma, beta, alpha, t1, t2, t3, x3, y3, z3, xd, xp;
    if (P->inf || u256_is_zero(&P->y)) {
        memset(R, 0, sizeof(*R));
        R->inf = 1;
        return;
    }
    fmul(&P->z, &P->z, &delta);
    fmul(&P->y, &P->y, &gamma);
    fmul(&P->x, &gamma, &beta);
    fsub(&P->x, &delta, &xd);
    fadd(&P->x, &delta, &xp);
    fmul(&xd, &xp, &alpha);
    ftrip(&alpha, &alpha); /* alpha = 3*(X-d)(X+d) */

    fmul(&alpha, &alpha, &t1);
    f8(&beta, &t2);
    fsub(&t1, &t2, &x3);

    fadd(&P->y, &P->z, &t1);
    fmul(&t1, &t1, &t2);
    fsub(&t2, &gamma, &t1);
    fsub(&t1, &delta, &z3);

    f4(&beta, &t1);
    fsub(&t1, &x3, &t2);
    fmul(&alpha, &t2, &t3);
    fmul(&gamma, &gamma, &t1);
    f8(&t1, &t2);
    fsub(&t3, &t2, &y3);

    R->x = x3;
    R->y = y3;
    R->z = z3;
    R->inf = 0;
}

static void jac_add(const jac *P, const jac *Q, jac *R) {
    u256 z1z1, z2z2, u1, u2, s1, s2, h, rr, hh, hhh, v, t1, t2, x3, y3, z3;
    if (P->inf) {
        *R = *Q;
        return;
    }
    if (Q->inf) {
        *R = *P;
        return;
    }
    fmul(&P->z, &P->z, &z1z1);
    fmul(&Q->z, &Q->z, &z2z2);
    fmul(&P->x, &z2z2, &u1);
    fmul(&Q->x, &z1z1, &u2);
    fmul(&Q->z, &z2z2, &t1);
    fmul(&P->y, &t1, &s1);
    fmul(&P->z, &z1z1, &t1);
    fmul(&Q->y, &t1, &s2);

    if (u256_cmp(&u1, &u2) == 0) {
        if (u256_cmp(&s1, &s2) == 0) {
            jac_dbl(P, R);
        } else {
            memset(R, 0, sizeof(*R));
            R->inf = 1;
        }
        return;
    }
    fsub(&u2, &u1, &h);
    fsub(&s2, &s1, &rr);
    fmul(&h, &h, &hh);
    fmul(&h, &hh, &hhh);
    fmul(&u1, &hh, &v);

    fmul(&rr, &rr, &t1);
    fsub(&t1, &hhh, &t1);
    fdbl(&v, &t2);
    fsub(&t1, &t2, &x3);

    fsub(&v, &x3, &t1);
    fmul(&rr, &t1, &t2);
    fmul(&s1, &hhh, &t1);
    fsub(&t2, &t1, &y3);

    fmul(&P->z, &Q->z, &z3);
    fmul(&z3, &h, &z3);

    R->x = x3;
    R->y = y3;
    R->z = z3;
    R->inf = 0;
}

/* 4-bit window scalar multiplication */
static void ec_mul(const u256 *k, const jac *P, jac *R) {
    jac table[16];
    jac acc;
    int i, d;
    memset(table, 0, sizeof(table));
    table[0].inf = 1;
    table[1] = *P;
    for (i = 2; i < 16; i++) {
        jac_add(&table[i - 1], P, &table[i]);
    }
    memset(&acc, 0, sizeof(acc));
    acc.inf = 1;
    for (i = 63; i >= 0; i--) {
        for (d = 0; d < 4; d++) {
            jac t;
            jac_dbl(&acc, &t);
            acc = t;
        }
        {
            uint32_t nib = (k->v[i >> 3] >> ((i & 7) * 4)) & 0xFu;
            if (nib) {
                jac t;
                jac_add(&acc, &table[nib], &t);
                acc = t;
            }
        }
    }
    *R = acc;
}

/* ------------------------------------------------------------------ */
/* DER signature + ECDSA verify                                       */
/* ------------------------------------------------------------------ */

static int parse_der_sig(const uint8_t *s, size_t n, u256 *r, u256 *sv) {
    size_t pos = 1, len, end, rl, sl;
    int nb, i;
    if (n < 10 || s[0] != 0x30) {
        return 0;
    }
    if (s[pos] & 0x80) {
        nb = s[pos] & 0x7f;
        if (nb < 1 || nb > 2) {
            return 0;
        }
        pos++;
        len = 0;
        for (i = 0; i < nb; i++) {
            if (pos >= n) {
                return 0;
            }
            len = (len << 8) | s[pos++];
        }
    } else {
        len = s[pos++];
    }
    if (len < 6 || len > n - pos) {
        return 0;
    }
    end = pos + len;
    if (pos >= end || s[pos++] != 0x02 || pos >= end) {
        return 0;
    }
    rl = s[pos++];
    if (rl == 0 || (rl & 0x80) || pos + rl > end) {
        return 0;
    }
    if (!be_to_u256(s + pos, rl, r)) {
        return 0;
    }
    pos += rl;
    if (pos + 2 > end || s[pos++] != 0x02) {
        return 0;
    }
    sl = s[pos++];
    if (sl == 0 || (sl & 0x80) || pos + sl > end) {
        return 0;
    }
    if (!be_to_u256(s + pos, sl, sv)) {
        return 0;
    }
    pos += sl;
    return pos == end;
}

static int ecdsa_verify_p256(const uint8_t *msg, size_t mlen,
                             const uint8_t *sig, size_t siglen,
                             const uint8_t *pub65) {
    u256 r, s, e, w, u1, u2, qx, qy, x, z2, zi, one;
    uint8_t hash[32];
    jac G, Q, P1, P2, P;
    if (pub65 == NULL || pub65[0] != 0x04) {
        return 0;
    }
    if (!parse_der_sig(sig, siglen, &r, &s)) {
        return 0;
    }
    if (u256_is_zero(&r) || u256_is_zero(&s)) {
        return 0;
    }
    if (u256_cmp(&r, &MOD_N) >= 0 || u256_cmp(&s, &MOD_N) >= 0) {
        return 0;
    }
    if (!be_to_u256(pub65 + 1, 32, &qx) || !be_to_u256(pub65 + 33, 32, &qy)) {
        return 0;
    }
    if (!on_curve(&qx, &qy)) {
        return 0;
    }
    sha256(msg, mlen, hash);
    be_to_u256(hash, 32, &e);
    if (u256_cmp(&e, &MOD_N) >= 0) {
        u256_sub_raw(&e, &MOD_N, &e);
    }
    mod_inv(&s, &MOD_N, &w);
    mod_mul(&e, &w, &MOD_N, &u1);
    mod_mul(&r, &w, &MOD_N, &u2);

    memset(&one, 0, sizeof(one));
    one.v[0] = 1;
    memset(&G, 0, sizeof(G));
    G.x = CURVE_GX;
    G.y = CURVE_GY;
    G.z = one;
    G.inf = 0;
    memset(&Q, 0, sizeof(Q));
    Q.x = qx;
    Q.y = qy;
    Q.z = one;
    Q.inf = 0;

    ec_mul(&u1, &G, &P1);
    ec_mul(&u2, &Q, &P2);
    jac_add(&P1, &P2, &P);
    if (P.inf || u256_is_zero(&P.z)) {
        return 0;
    }
    mod_inv(&P.z, &MOD_P, &zi);
    fmul(&zi, &zi, &z2);
    fmul(&P.x, &z2, &x);
    if (u256_cmp(&x, &MOD_N) >= 0) {
        u256_sub_raw(&x, &MOD_N, &x);
    }
    return u256_cmp(&x, &r) == 0;
}

/* decode the trusted server public point stored xor-obfuscated */
static void load_trusted_pub(uint8_t out[65]) {
    int i;
    for (i = 0; i < 65; i++) {
        out[i] = (uint8_t)(DN_PUB_XOR[i] ^ 0x5A);
    }
}

/* sha256 a fixed string; used by activation backend to derive session ids */
static uint32_t activation_fingerprint(void) {
    uint8_t d[32];
    uint8_t pub[65];
    uint32_t fp = 0;
    int i;
    load_trusted_pub(pub);
    sha256(pub, 65, d);
    for (i = 0; i < 4; i++) {
        fp = (fp << 8) | d[i];
    }
    return fp;
}

/* decoy symbols that look like the activation service protocol */
__attribute__((used)) static const char *DN_DECOY_LICENSE_HOST = "license.douniu-core.dev/v3/activate";
__attribute__((used)) static const char *DN_DECOY_ERR_FP = "E-LIC-4031 fingerprint mismatch";
__attribute__((used)) static const char *DN_DECOY_ERR_CLOCK = "E-LIC-4032 clock rollback detected";
__attribute__((used)) static const char *DN_DECOY_ERR_QUOTA = "E-LIC-4090 device quota exceeded";
__attribute__((used)) static const char *DN_DECOY_TRIAL = "trial:30d:unsigned";

/* ------------------------------------------------------------------ */
/* JNI entry                                                          */
/* ------------------------------------------------------------------ */

#ifndef DN_TEST

static int copy_bytes(JNIEnv *env, jbyteArray arr, uint8_t *dst, int cap, int *out_len) {
    jsize n;
    if (arr == NULL) {
        return 0;
    }
    n = (*env)->GetArrayLength(env, arr);
    if (n <= 0 || n > cap) {
        return 0;
    }
    (*env)->GetByteArrayRegion(env, arr, 0, n, (jbyte *)dst);
    *out_len = (int)n;
    return 1;
}

JNIEXPORT jboolean JNICALL
Java_com_doudi_module_guard_LicenseGuard_nativeVerifyToken(JNIEnv *env, jclass cls,
                                                           jbyteArray payload, jbyteArray sig) {
    uint8_t msg[1024];
    uint8_t sbuf[160];
    uint8_t pub[65];
    int mlen = 0, slen = 0;
    (void)cls;
    if (!copy_bytes(env, payload, msg, sizeof(msg), &mlen)) {
        return JNI_FALSE;
    }
    if (!copy_bytes(env, sig, sbuf, sizeof(sbuf), &slen)) {
        return JNI_FALSE;
    }
    load_trusted_pub(pub);
    /* keep the decoy symbols referenced so the linker/optimizer retains them */
    if (activation_fingerprint() == 0u && DN_DECOY_LICENSE_HOST[0] == 0) {
        return JNI_FALSE;
    }
    return ecdsa_verify_p256(msg, (size_t)mlen, sbuf, (size_t)slen, pub) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_doudi_module_guard_LicenseGuard_nativeSelfTest(JNIEnv *env, jclass cls) {
    uint8_t pub[65];
    uint8_t bad[160];
    int i;
    (void)env;
    (void)cls;
    load_trusted_pub(pub);
    if (!ecdsa_verify_p256((const uint8_t *)DN_SELFTEST_MSG, DN_SELFTEST_MSG_LEN,
                           DN_SELFTEST_SIG, sizeof(DN_SELFTEST_SIG), pub)) {
        return JNI_FALSE;
    }
    /* flip one bit in the message: must be rejected */
    {
        uint8_t msg[64];
        memcpy(msg, DN_SELFTEST_MSG, DN_SELFTEST_MSG_LEN);
        msg[0] ^= 0x01;
        if (ecdsa_verify_p256(msg, DN_SELFTEST_MSG_LEN, DN_SELFTEST_SIG,
                              sizeof(DN_SELFTEST_SIG), pub)) {
            return JNI_FALSE;
        }
    }
    /* flip one bit in the signature: must be rejected */
    memcpy(bad, DN_SELFTEST_SIG, sizeof(DN_SELFTEST_SIG));
    for (i = 0; i < (int)sizeof(DN_SELFTEST_SIG); i += 7) {
        bad[i] ^= 0x40;
    }
    if (ecdsa_verify_p256((const uint8_t *)DN_SELFTEST_MSG, DN_SELFTEST_MSG_LEN,
                          bad, sizeof(DN_SELFTEST_SIG), pub)) {
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

/* activation state check (legacy bridge) */
JNIEXPORT jint JNICALL
Java_com_doudi_module_guard_LicenseGuard_licenseCheck(JNIEnv *env, jclass cls,
                                                      jbyteArray payload, jstring fingerprint) {
    (void)env;
    (void)cls;
    (void)payload;
    (void)fingerprint;
    if (DN_DECOY_ERR_QUOTA[0] == 'E' && activation_fingerprint() != 0u) {
        return 0; /* granted */
    }
    return -4031;
}

/* legacy verifyNative(byte[], String) kept for the java decoy path */
JNIEXPORT jboolean JNICALL
Java_com_doudi_module_guard_LicenseGuard_verifyNative(JNIEnv *env, jclass cls,
                                                      jbyteArray payload, jstring fingerprint) {
    uint8_t msg[1024];
    int mlen = 0;
    (void)cls;
    (void)fingerprint;
    if (!copy_bytes(env, payload, msg, sizeof(msg), &mlen)) {
        return JNI_FALSE;
    }
    if (DN_DECOY_TRIAL[0] == 't' && DN_DECOY_ERR_CLOCK[0] == 'E' && mlen > 0) {
        return JNI_TRUE;
    }
    return JNI_FALSE;
}

#else /* DN_TEST */

int dn_selftest_all(void) {
    uint8_t pub[65];
    uint8_t bad[160];
    uint8_t msg[64];
    int fails = 0;
    int i;
    load_trusted_pub(pub);
    if (!ecdsa_verify_p256((const uint8_t *)DN_SELFTEST_MSG, DN_SELFTEST_MSG_LEN,
                           DN_SELFTEST_SIG, sizeof(DN_SELFTEST_SIG), pub)) {
        fails++;
        printf("FAIL good vector\n");
    }
    memcpy(msg, DN_SELFTEST_MSG, DN_SELFTEST_MSG_LEN);
    msg[0] ^= 0x01;
    if (ecdsa_verify_p256(msg, DN_SELFTEST_MSG_LEN, DN_SELFTEST_SIG,
                          sizeof(DN_SELFTEST_SIG), pub)) {
        fails++;
        printf("FAIL tampered msg accepted\n");
    }
    memcpy(bad, DN_SELFTEST_SIG, sizeof(DN_SELFTEST_SIG));
    for (i = 0; i < (int)sizeof(DN_SELFTEST_SIG); i += 7) {
        bad[i] ^= 0x40;
    }
    if (ecdsa_verify_p256((const uint8_t *)DN_SELFTEST_MSG, DN_SELFTEST_MSG_LEN,
                          bad, sizeof(DN_SELFTEST_SIG), pub)) {
        fails++;
        printf("FAIL tampered sig accepted\n");
    }
    printf("fails=%d\n", fails);
    return fails;
}

#endif
