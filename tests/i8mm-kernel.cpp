// Build with the pinned native source, so this exercises the actual dispatcher.
#include "plamo3_nano.cpp"

// Bionic needs 64-byte TLS alignment when started as a static executable.
alignas(64) static thread_local volatile unsigned char tls_anchor;

static uint32_t random_u32() {
    static uint32_t state = 0x84ac736bu;
    state ^= state << 13;
    state ^= state >> 17;
    state ^= state << 5;
    return state;
}

static bool check_q4(int rows, int cols, int threads, bool extremes) {
    const size_t rb = row_bytes(cols, QT_Q4_0);
    constexpr uint16_t scales[] = {0x0001, 0x0400, 0x2c00, 0x3266, 0x3c00, 0x4751, 0xb680};
    std::vector<uint8_t> weights(rows * rb);
    for (int r = 0; r < rows; ++r) {
        for (int b = 0; b < cols / 32; ++b) {
            uint8_t* blk = weights.data() + r * rb + 18 * b;
            const uint16_t scale = scales[random_u32() % (sizeof(scales) / sizeof(scales[0]))];
            memcpy(blk, &scale, 2);
            for (int i = 0; i < 16; ++i) {
                blk[2 + i] = extremes ? ((r + b) % 2 ? 0 : 255) : (uint8_t)random_u32();
            }
        }
    }
    ActQ8 act;
    act.q.resize(cols);
    act.s32.resize(cols / 32);
    for (int i = 0; i < cols; ++i) {
        act.q[i] = extremes ? ((i / 8) % 2 ? -128 : 127) : (int8_t)(random_u32() & 255u);
    }
    for (float& scale : act.s32) scale = (float)(random_u32() & 32767u) / 129.0f;

    ThreadPool pool;
    pool.init(threads);
    std::vector<float> actual(rows);
    pool.matvec(weights.data(), act, actual.data(), rows, cols, QT_Q4_0);
    pool.destroy();
    for (int r = 0; r < rows; ++r) {
        const uint8_t* w = weights.data() + r * rb;
        const float expected = dot_q4_0_q8_neon(w, act, cols);
        const float previous = dot_q4_0_q8(w, act, cols);
        if (memcmp(&actual[r], &expected, sizeof(float)) != 0 ||
            memcmp(&actual[r], &previous, sizeof(float)) != 0) {
            fprintf(stderr, "Q4 mismatch: rows=%d cols=%d threads=%d row=%d: %a != %a / %a\n",
                    rows, cols, threads, r, actual[r], expected, previous);
            return false;
        }
    }
    return true;
}

int main(int argc, char** argv) {
    tls_anchor = 1;
    const char* kernel = plamo3_cpu_kernel();
    if (argc > 1 && strcmp(kernel, argv[1]) != 0) {
        fprintf(stderr, "Expected %s, selected %s\n", argv[1], kernel);
        return 1;
    }
    for (int cols : {32, 64, 96, 1536, 2048, 6144}) {
        for (int rows : {1, 2, 3, 259, 260}) {
            for (int threads : {1, 3, 4}) {
                if (!check_q4(rows, cols, threads, false) ||
                    !check_q4(rows, cols, threads, true)) return 1;
            }
        }
    }
    printf("Q4 kernel %s: bit-identical to NEON and previous dispatch\n", kernel);
    return 0;
}
