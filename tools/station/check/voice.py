"""Голос для колонки отвечает звуком нужного вида, и отказы у него понятные: python voice.py <адрес>."""

import array
import json
import sys
import time
import urllib.error
import urllib.request

PHRASE = "Привет! Я OMNIX, сегодня двадцать седьмое декабря, и я готов помогать."


def ask(text: str) -> tuple[int, bytes, float]:
    request = urllib.request.Request(sys.argv[1] + "/speak", json.dumps({"text": text}).encode())
    started = time.monotonic()
    try:
        with urllib.request.urlopen(request, timeout=60) as answer:
            return answer.status, answer.read(), time.monotonic() - started
    except urllib.error.HTTPError as refusal:
        return refusal.code, b"", time.monotonic() - started


for text in (PHRASE, PHRASE * 10):
    status, sound, took = ask(text)
    samples = array.array("h", sound)
    seconds = len(samples) / 16_000
    print(f"{len(text)} знаков: {seconds:.1f} с звука за {took:.1f} с, пик {max(map(abs, samples))}")
    assert status == 200
    # Речь занимает 8–25 знаков в секунду: иначе частота звука не та, что обещана колонке.
    assert 8 < len(text) / seconds < 25
    assert 3_000 < max(map(abs, samples)) < 32_767

assert ask("***")[0] == 422
assert ask("а" * 1_001)[0] == 400
