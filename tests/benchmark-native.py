#!/usr/bin/env python3
"""Interleave two microPLaMo C API builds, checking each streamed token."""
import argparse
import ctypes as c
import os
import statistics
import time
from contextlib import contextmanager

CASES = [
    ('Good morning. Could you tell me where the nearest station is?', '', 'ja'),
    ('Please close the window before you leave the room.', 'en', 'ja'),
    ('明日の会議は午後三時から始まります。', '', 'en'),
    ('この電車は東京駅に止まりますか。', 'ja', 'en'),
]


class Stats(c.Structure):
    _fields_ = [('prompt', c.c_int), ('generated', c.c_int), ('prefill', c.c_double),
                ('decode', c.c_double), ('rate', c.c_double), ('model', c.c_size_t),
                ('kv', c.c_size_t)]


Callback = c.CFUNCTYPE(c.c_int, c.c_char_p, c.c_void_p)


@contextmanager
def engine(path, model, threads):
    lib = c.CDLL(os.path.abspath(path))
    lib.plamo3_open.argtypes = [c.c_char_p, c.c_int, c.c_int]
    lib.plamo3_open.restype = c.c_void_p
    lib.plamo3_close.argtypes = [c.c_void_p]
    lib.plamo3_close.restype = None
    lib.plamo3_translate.argtypes = [c.c_void_p, *([c.c_char_p] * 4), c.c_int, Callback,
                                    c.c_void_p, c.POINTER(c.c_char), c.c_size_t, c.POINTER(Stats)]
    lib.plamo3_translate.restype = c.c_int
    ctx = lib.plamo3_open(os.fsencode(model), 2048, threads)
    if not ctx:
        raise RuntimeError(f'Cannot open model with {path}')
    try:
        yield lib, ctx
    finally:
        lib.plamo3_close(ctx)


def translate(instance, case, cancel_at=None):
    lib, ctx = instance
    text, source, target = case
    pieces = []
    stats = Stats()
    out = c.create_string_buffer(65536)

    @Callback
    def emit(piece, _):
        pieces.append(piece)
        return int(len(pieces) == cancel_at)

    start = time.perf_counter()
    n = lib.plamo3_translate(ctx, text.encode(), source.encode(), target.encode(),
                            b'polite' if target == 'ja' else b'', 96, emit, None,
                            out, len(out), c.byref(stats))
    elapsed = (time.perf_counter() - start) * 1000
    if not (0 < n == len(pieces) == stats.generated) or out.value != b''.join(pieces):
        raise RuntimeError(f'Invalid output or token count ({n}) for {case}')
    return (stats.prompt, pieces), (stats.prefill, stats.decode, elapsed)


def benchmark(engines, rounds):
    reference = {}
    timings = [[], []]
    # Round zero warms both contexts. Reverse order each round to limit drift.
    for r in range(rounds + 1):
        for case in CASES:
            for index in (r % 2, 1 - r % 2):
                result, timing = translate(engines[index], case)
                if result != reference.setdefault(case, result):
                    raise RuntimeError(f'Token mismatch: engine {index}, round {r}, {case}')
                if r:
                    timings[index].append(timing)
    longest = max(CASES, key=lambda case: len(reference[case][1]))
    following = CASES[(CASES.index(longest) + 1) % len(CASES)]
    prompt, pieces = reference[longest]
    for instance in engines:
        if len(pieces) <= 2 or translate(instance, longest, 2)[0] != (prompt, pieces[:2]):
            raise RuntimeError('Cancellation failed')
        if translate(instance, following)[0] != reference[following]:
            raise RuntimeError('Output changed after cancellation')
    print(f'{len(timings[0])} measured pairs: identical tokens; cancel and resume OK')
    for label, runs in zip(('A', 'B'), timings):
        print(label, 'prefill / decode / wall (ms)')
        for func in (statistics.median, statistics.mean):
            print(func.__name__, *(round(func(values), 2) for values in zip(*runs)))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('baseline')
    parser.add_argument('optimized')
    parser.add_argument('model')
    parser.add_argument('--rounds', type=int, default=4)
    parser.add_argument('--threads', type=int, default=4, choices=range(1, 17))
    parser.add_argument('--optimized-threads', type=int, choices=range(1, 17))
    args = parser.parse_args()
    if args.rounds < 1:
        parser.error('rounds must be positive')
    with engine(args.baseline, args.model, args.threads) as a, \
            engine(args.optimized, args.model, args.optimized_threads or args.threads) as b:
        benchmark((a, b), args.rounds)
