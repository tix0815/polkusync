"""Heatshrink-Dekompression (LZSS), Parameter der Uhr: window 2^7, lookahead 2^5.

Eigenimplementierung des Formats von https://github.com/atomicobject/heatshrink
(ISC): Bitstrom MSB-zuerst; Tag 1 = Literal (8 Bit), Tag 0 = Rückverweis aus
Index (window Bits, Abstand-1) und Zähler (lookahead Bits, Länge-1).
"""

from __future__ import annotations


def decode(data: bytes, window_bits: int = 7, lookahead_bits: int = 5) -> bytes:
    out = bytearray()
    pos = 0
    total = len(data) * 8

    def read(n: int) -> int | None:
        nonlocal pos
        if pos + n > total:
            return None
        value = 0
        for _ in range(n):
            value = (value << 1) | ((data[pos >> 3] >> (7 - (pos & 7))) & 1)
            pos += 1
        return value

    while True:
        tag = read(1)
        if tag is None:
            break
        if tag:
            literal = read(8)
            if literal is None:
                break
            out.append(literal)
        else:
            index = read(window_bits)
            count = read(lookahead_bits)
            if index is None or count is None:
                break
            distance = index + 1
            for _ in range(count + 1):
                out.append(out[-distance] if distance <= len(out) else 0)
    return bytes(out)
