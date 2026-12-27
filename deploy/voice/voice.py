"""Голос OMNIX для колонки: текст в запросе, звук PCM16 моно 16 кГц в ответе.

Работает рядом с сервером OMNIX во внутренней сети, наружу не выставлен. Это тот же русский голос,
что говорит в приложении без интернета (Piper через sherpa-onnx). Текст не пишется в журнал и не хранится.
"""

import ctypes
import gc
import hashlib
import json
import os
import re
import shutil
import sys
import threading
import time
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import numpy as np

RATE = 16_000
MAX_TEXT = 1_000
MAX_BODY = 8_192
MAX_WAITING = 4
SENTENCE = 220
IDLE_SECONDS = 15 * 60
MODEL_SHA256 = "708cfee0563b598e0c0d6fe427863c2f8ff27228b3da8bfa62dfc8be0fffce60"


def prepare(archive: Path, home: Path) -> Path:
    """Распаковывает голос один раз; архив, который не совпал с нашим, не трогаем."""
    model = home / "ru-voice"
    ready = home / f"ready-{MODEL_SHA256[:12]}"
    if ready.exists():
        return model
    digest = hashlib.sha256()
    with archive.open("rb") as source:
        for block in iter(lambda: source.read(1 << 20), b""):
            digest.update(block)
    if digest.hexdigest() != MODEL_SHA256:
        raise SystemExit(f"{archive}: это не голос OMNIX, контрольная сумма не совпала")
    shutil.rmtree(model, ignore_errors=True)
    with zipfile.ZipFile(archive) as packed:
        names = packed.namelist()
        inside = all(name.startswith("ru-voice/") for name in names)
        packed.extractall(home if inside else model)
    ready.touch()
    return model


def sentences(text: str) -> list[str]:
    """Короткие куски: голос ровнее держит интонацию, а длинная фраза не занимает память разом."""
    text = re.sub(r"\s+", " ", re.sub(r"[*_#`>|]+", " ", text)).strip()
    parts: list[str] = []
    for sentence in re.split(r"(?<=[.!?…])\s+", text):
        while len(sentence) > SENTENCE:
            cut = max(sentence.rfind(mark, 0, SENTENCE) for mark in (", ", "; ", ": ", " "))
            cut = cut if cut > 0 else SENTENCE
            parts.append(sentence[: cut + 1].strip())
            sentence = sentence[cut + 1:].strip()
        if re.search(r"\w", sentence):
            parts.append(sentence)
    return parts


def resample(samples: np.ndarray, source: int, target: int) -> np.ndarray:
    if source == target or not len(samples):
        return samples
    size = round(len(samples) * target / source)
    # Спектр обрезается на новой частоте Найквиста, поэтому лишнего звона нет.
    spectrum = np.fft.rfft(samples)[: size // 2 + 1]
    return np.fft.irfft(spectrum, size) * (size / len(samples))


class Voice:
    """Голос занимает четверть гигабайта, а сервер общий: после тишины он выгружается из памяти."""

    def __init__(self, model: Path):
        self.model = model
        self.tts = None
        self.used = 0.0
        self.lock = threading.Lock()
        self.waiting = 0
        self.gate = threading.Lock()

    def load(self):
        import sherpa_onnx

        model = self.model

        config = sherpa_onnx.OfflineTtsConfig(
            model=sherpa_onnx.OfflineTtsModelConfig(
                vits=sherpa_onnx.OfflineTtsVitsModelConfig(
                    model=str(model / "model.onnx"),
                    tokens=str(model / "tokens.txt"),
                    data_dir=str(model / "espeak-ng-data"),
                    # Те же настройки, что у голоса в приложении (OfflineVoice.RU_TUNING).
                    noise_scale=0.3,
                    noise_scale_w=0.5,
                    length_scale=1.1,
                ),
                num_threads=1,
            ),
            max_num_sentences=1,
        )
        return sherpa_onnx.OfflineTts(config)

    def rest(self, idle: float = IDLE_SECONDS) -> bool:
        with self.lock:
            if self.tts is None or time.monotonic() - self.used < idle:
                return False
            self.tts = None
            gc.collect()
            if sys.platform == "linux":
                ctypes.CDLL("libc.so.6").malloc_trim(0)
            return True

    def enter(self) -> bool:
        with self.gate:
            if self.waiting >= MAX_WAITING:
                return False
            self.waiting += 1
            return True

    def leave(self) -> None:
        with self.gate:
            self.waiting -= 1

    def speak(self, text: str) -> bytes:
        pause = np.zeros(int(RATE * 0.12), dtype=np.float32)
        out: list[np.ndarray] = []
        parts = sentences(text)
        if not parts:
            return b""
        with self.lock:
            self.tts = self.tts or self.load()
            for sentence in parts:
                audio = self.tts.generate(sentence, sid=0, speed=1.0)
                out += [resample(np.asarray(audio.samples, dtype=np.float32), audio.sample_rate, RATE), pause]
            self.used = time.monotonic()
        joined = np.concatenate(out)
        peak = float(np.max(np.abs(joined)))
        if peak > 0.97:
            joined = joined * (0.97 / peak)
        return (joined * 32767).astype("<i2").tobytes()


class Handler(BaseHTTPRequestHandler):
    voice: Voice
    protocol_version = "HTTP/1.1"
    timeout = 15

    def do_GET(self):
        self.answer(200 if self.path == "/health" else 404, b"{}", "application/json")

    def do_POST(self):
        length = int(self.headers.get("Content-Length") or 0)
        if self.path != "/speak" or not 0 < length <= MAX_BODY:
            self.close_connection = True
            return self.answer(400, b"{}", "application/json")
        try:
            text = json.loads(self.rfile.read(length))["text"]
        except (ValueError, KeyError, TypeError):
            return self.answer(400, b"{}", "application/json")
        if not isinstance(text, str) or not 0 < len(text) <= MAX_TEXT:
            return self.answer(400, b"{}", "application/json")
        if not self.voice.enter():
            return self.answer(503, b"{}", "application/json")
        try:
            started = time.monotonic()
            sound = self.voice.speak(text)
            print(
                f"chars={len(text)} audio={len(sound) / 2 / RATE:.1f}s took={time.monotonic() - started:.2f}s",
                flush=True,
            )
        finally:
            self.voice.leave()
        self.answer(200 if sound else 422, sound, "application/octet-stream")

    def answer(self, status: int, body: bytes, kind: str):
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *_):
        """Стандартный журнал пишет адреса и пути — нам хватает своей строки."""


def watch(voice: Voice):
    while True:
        time.sleep(60)
        if voice.rest():
            print("voice is resting", flush=True)


def main():
    archive = Path(os.environ.get("VOICE_ARCHIVE", "/models/ru-voice.zip"))
    home = Path(os.environ.get("VOICE_HOME", "/voice"))
    Handler.voice = Voice(prepare(archive, home))
    Handler.voice.speak("Готово.")
    threading.Thread(target=watch, args=(Handler.voice,), daemon=True).start()
    port = int(os.environ.get("PORT", "8091"))
    server = ThreadingHTTPServer((os.environ.get("BIND_HOST", "0.0.0.0"), port), Handler)
    server.daemon_threads = True
    print("voice is ready", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    sys.exit(main())
