#!/usr/bin/env python3
"""Дельта-обновление APK: скачивать только изменившиеся части, а не 160 МБ.

В APK OMNIX ~157 МБ занимают модели и нативные библиотеки, которые от сборки к
сборке не меняются; правки кода — это classes.dex и ресурсы (~6 МБ). Дельта
описывает новый APK как последовательность «скопировать N байт из старого APK
со смещения X» и «вставить эти байты». Телефон собирает новый APK из уже
установленного (applicationInfo.sourceDir) и проверяет SHA-256 результата —
байт-в-байт тот же подписанный файл, подпись не трогается.

Формат OXD1 (big-endian):
    "OXD1" | u64 размер нового | 32 байта SHA-256 нового | 32 байта SHA-256 старого
    | deflate-поток операций:
        0x01 COPY  u64 смещение в старом, u64 длина
        0x02 DATA  u32 длина, байты
        0x00 END

Использование:
    apkdelta.py make  old.apk new.apk out.apkdelta
    apkdelta.py apply old.apk patch.apkdelta out.apk
"""
import hashlib
import struct
import sys
import zlib

MAGIC = b"OXD1"
OP_END, OP_COPY, OP_DATA = 0, 1, 2
MIN_COPY = 64  # короче — дешевле вставить, чем описать копию


def _entries(buf):
    """Записи zip: имя -> (crc, метод, сжатый размер, смещение данных)."""
    eocd = buf.rfind(b"PK\x05\x06")
    if eocd < 0:
        raise ValueError("не zip: нет конца центрального каталога")
    count, cd_size, cd_off = struct.unpack("<HII", buf[eocd + 10:eocd + 20])
    result = {}
    p = cd_off
    for _ in range(count):
        if buf[p:p + 4] != b"PK\x01\x02":
            raise ValueError("битый центральный каталог")
        method, = struct.unpack("<H", buf[p + 10:p + 12])
        crc, csize = struct.unpack("<II", buf[p + 16:p + 24])
        nlen, elen, clen = struct.unpack("<HHH", buf[p + 28:p + 34])
        lho, = struct.unpack("<I", buf[p + 42:p + 46])
        name = buf[p + 46:p + 46 + nlen]
        lnlen, lelen = struct.unpack("<HH", buf[lho + 26:lho + 30])
        data_off = lho + 30 + lnlen + lelen
        result[name] = (crc, method, csize, data_off)
        p += 46 + nlen + elen + clen
    return result


def make(old, new):
    old_entries = _entries(old)
    new_entries = _entries(new)
    copies = []  # (смещение в новом, смещение в старом, длина)
    for name, (crc, method, csize, off) in new_entries.items():
        prev = old_entries.get(name)
        if prev is None or csize < MIN_COPY:
            continue
        pcrc, pmethod, pcsize, poff = prev
        if (pcrc, pmethod, pcsize) != (crc, method, csize):
            continue
        if old[poff:poff + csize] != new[off:off + csize]:
            continue
        copies.append((off, poff, csize))
    copies.sort()

    ops = bytearray()
    pos = 0

    def data(chunk):
        for i in range(0, len(chunk), 1 << 20):
            part = chunk[i:i + (1 << 20)]
            ops.extend(struct.pack(">BI", OP_DATA, len(part)))
            ops.extend(part)

    for new_off, old_off, length in copies:
        if new_off < pos:
            continue
        if new_off > pos:
            data(new[pos:new_off])
        ops.extend(struct.pack(">BQQ", OP_COPY, old_off, length))
        pos = new_off + length
    if pos < len(new):
        data(new[pos:])
    ops.append(OP_END)

    header = MAGIC + struct.pack(">Q", len(new)) + hashlib.sha256(new).digest() + hashlib.sha256(old).digest()
    return header + zlib.compress(bytes(ops), 9)


def apply(old, patch):
    if patch[:4] != MAGIC:
        raise ValueError("не дельта OXD1")
    new_size, = struct.unpack(">Q", patch[4:12])
    new_sha = patch[12:44]
    old_sha = patch[44:76]
    if hashlib.sha256(old).digest() != old_sha:
        raise ValueError("дельта сделана не от этого APK")
    ops = zlib.decompress(patch[76:])
    out = bytearray()
    p = 0
    while True:
        op = ops[p]
        p += 1
        if op == OP_END:
            break
        if op == OP_COPY:
            off, length = struct.unpack(">QQ", ops[p:p + 16])
            p += 16
            out.extend(old[off:off + length])
        elif op == OP_DATA:
            length, = struct.unpack(">I", ops[p:p + 4])
            p += 4
            out.extend(ops[p:p + length])
            p += length
        else:
            raise ValueError("неизвестная операция %d" % op)
    if len(out) != new_size or hashlib.sha256(out).digest() != new_sha:
        raise ValueError("собранный APK не совпал с ожидаемым")
    return bytes(out)


def main(argv):
    if len(argv) != 5 or argv[1] not in ("make", "apply"):
        print(__doc__)
        return 2
    with open(argv[2], "rb") as f:
        first = f.read()
    with open(argv[3], "rb") as f:
        second = f.read()
    result = make(first, second) if argv[1] == "make" else apply(first, second)
    with open(argv[4], "wb") as f:
        f.write(result)
    if argv[1] == "make":
        # Проверка сразу: дельта, которая не собирает тот же APK, не публикуется.
        assert apply(first, result) == second
        print("delta %s: %.1f MB (full %.1f MB)" % (argv[4], len(result) / 1e6, len(second) / 1e6))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
