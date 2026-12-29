#ifndef PLAMO3_I8MM_KERNEL_H
#define PLAMO3_I8MM_KERNEL_H

/*
 * I8MM Q4_0 x Q8 dot product for two packed weight rows at once.
 *
 * Included by plamo3_nano.cpp after the Q4_0/Q8 definitions.  It relies on
 * the parent translation unit for <arm_neon.h>, ActQ8, fp16_to_fp32() and
 * PLAMO3_I8MM_ATTR; there is no repacking or model-format change.
 *
 * Q4_0 block (18 bytes):
 *   uint16_t fp16 scale, then 16 bytes qs[]:
 *     low nibble  of qs[j] is weight column j,
 *     high nibble of qs[j] is weight column j + 16.
 * Dequantized weight is (nibble - 8) * scale.
 *
 * SMMLA mapping used here.  With
 *   A = [ r0 k0..k3, r0 k4..k7, r1 k0..k3, r1 k4..k7 ]
 *   B = [ x  k0..k3, x  k4..k7, x  k0..k3, x  k4..k7 ]
 * vmmlaq_s32() accumulates the row/column products
 *   [ r0.x, r0.x, r1.x, r1.x ]
 * over the eight columns k0..k7.  The second B half is a duplicate of the
 * first because there is only one activation vector; lanes 0 and 2 carry the
 * two useful results, lanes 1 and 3 mirror them.
 */
#if defined(__aarch64__) && defined(__ARM_NEON)

static PLAMO3_I8MM_ATTR void dot2_q4_0_q8_i8mm(
    const uint8_t* w0,
    const uint8_t* w1,
    const ActQ8& act,
    int cols,
    float* out)
{
    const int nb = cols / 32;
    const int8_t* qx = act.q.data();
    const float*  sx = act.s32.data();

    const uint8x16_t mask_lo = vdupq_n_u8(0x0F);
    const int8x16_t  sub8    = vdupq_n_s8(8);
    float sum0 = 0.0f;
    float sum1 = 0.0f;

    for (int b = 0; b < nb; ++b) {
        const uint8_t* blk0 = w0 + b * 18;
        const uint8_t* blk1 = w1 + b * 18;

        uint16_t dh0, dh1;
        memcpy(&dh0, blk0, 2);
        memcpy(&dh1, blk1, 2);
        const float dw0 = fp16_to_fp32(dh0);
        const float dw1 = fp16_to_fp32(dh1);

        // Combine the two rows' packed payloads by 64-bit halves:
        //   lo = [row0 bytes 0..7,  row1 bytes 0..7]
        //   hi = [row0 bytes 8..15, row1 bytes 8..15]
        const uint64x2_t p0 = vreinterpretq_u64_u8(vld1q_u8(blk0 + 2));
        const uint64x2_t p1 = vreinterpretq_u64_u8(vld1q_u8(blk1 + 2));
        const uint8x16_t lo = vreinterpretq_u8_u64(vtrn1q_u64(p0, p1));
        const uint8x16_t hi = vreinterpretq_u8_u64(vtrn2q_u64(p0, p1));

        // Four 8-column groups: columns 0..7, 8..15, 16..23, 24..31.
        const int8x16_t a0 = vsubq_s8(vreinterpretq_s8_u8(vandq_u8(lo, mask_lo)), sub8);
        const int8x16_t a1 = vsubq_s8(vreinterpretq_s8_u8(vandq_u8(hi, mask_lo)), sub8);
        const int8x16_t a2 = vsubq_s8(vreinterpretq_s8_u8(vshrq_n_u8(lo, 4)), sub8);
        const int8x16_t a3 = vsubq_s8(vreinterpretq_s8_u8(vshrq_n_u8(hi, 4)), sub8);

        // Broadcast each 8-byte activation group to both SMMLA halves.
        const int64x2_t x0 = vreinterpretq_s64_s8(vld1q_s8(qx + b * 32));
        const int64x2_t x1 = vreinterpretq_s64_s8(vld1q_s8(qx + b * 32 + 16));
        const int8x16_t b0 = vreinterpretq_s8_s64(vdupq_laneq_s64(x0, 0));
        const int8x16_t b1 = vreinterpretq_s8_s64(vdupq_laneq_s64(x0, 1));
        const int8x16_t b2 = vreinterpretq_s8_s64(vdupq_laneq_s64(x1, 0));
        const int8x16_t b3 = vreinterpretq_s8_s64(vdupq_laneq_s64(x1, 1));

        int32x4_t acc = vdupq_n_s32(0);
        acc = vmmlaq_s32(acc, a0, b0);
        acc = vmmlaq_s32(acc, a1, b1);
        acc = vmmlaq_s32(acc, a2, b2);
        acc = vmmlaq_s32(acc, a3, b3);

        // Lane 0 is the full 32-column integer dot for row 0; lane 2 for row 1.
        const int32_t s0 = vgetq_lane_s32(acc, 0);
        const int32_t s1 = vgetq_lane_s32(acc, 2);
        // Keep exactly the baseline's per-block rounding:
        //   t = dw * sx[b] (rounded), then fma(t, (float)s, sum).
        sum0 += (dw0 * sx[b]) * (float)s0;
        sum1 += (dw1 * sx[b]) * (float)s1;
    }

    out[0] = sum0;
    out[1] = sum1;
}

#endif
#endif
