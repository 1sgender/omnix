"""Потоковая версия сети отпечатков openWakeWord для «Омни».

embedding_model.onnx каждые 80 мс заново считает окно в 76 мел-кадров, хотя новых в нём 8. Свёртки
сети по времени идут без отступов, а шаг по времени ровно 8 кадров, поэтому каждый слой может
досчитать только новые строки, если помнит две последние строки своего входа. Веса те же, числа на
выходе те же. Приём подсмотрен в YaJarvis (github.com/newfpv/YaJarvis, MIT), код свой.

    python scripts/wake_stream_model.py                   # собрать embedding_stream.onnx и сверить
    python scripts/wake_stream_model.py --check [a.wav]   # только сверить лежащую в assets; записи 16 кГц моно
    python scripts/wake_stream_model.py --golden          # эталон для OwwPipelineInstrumentedTest: прежняя сеть

Вход: mel [1, 8, 32, 1] — новые кадры, state [1, STATE] — память слоёв (в начале нули).
Выход: embedding [1, 96] и новая память. Верный отпечаток — когда прошло 76 кадров и больше.
"""

import math
import sys
import wave
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
from onnx import TensorProto, helper, numpy_helper

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "app/src/main/assets/wakeword"
SOURCE = ROOT / "training/wakeword_models/embedding_model.onnx"
TARGET = ASSETS / "embedding_stream.onnx"
STEP, BINS, WINDOW, KEEP = 8, 32, 76, 2
# Конвейер приложения (OpenWakeWordPipeline.kt): кусок, оверлап, прогрев тишиной, окно классификатора.
CHUNK, OVERLAP, WARMUP, FRAMES = 1280, 480, 25, 16
# Синтетическое «о-м-н-и» для сверки: мс, громкость, две форманты; между точками — линейно.
WORD = [(400, 0.0, 450, 900), (430, 1.0, 450, 900), (580, 1.0, 450, 900), (605, 0.4, 250, 1100),
        (770, 0.4, 250, 1600), (795, 0.9, 300, 2300), (1050, 0.7, 300, 2300), (1110, 0.0, 300, 2300)]


def build() -> onnx.ModelProto:
    source = onnx.load(SOURCE)
    weights = {i.name: i for i in source.graph.initializer}
    nodes, used, states = [], {}, []
    rows, channels, bins = STEP, 1, BINS

    def constant(name, values):
        used[name] = numpy_helper.from_array(np.array(values, dtype=np.int64), name)
        return name

    renamed = {}
    body = list(source.graph.node)
    assert body[0].op_type == body[-1].op_type == "Reshape"
    nodes.append(helper.make_node("Reshape", ["mel", constant("in_shape", [1, 1, STEP, BINS])], ["x0"]))
    renamed[body[0].output[0]] = "x0"

    for index, node in enumerate(body[1:-1], 1):
        inputs = [renamed.get(name, name) for name in node.input]
        for name in node.input:
            if name in weights:
                used[name] = weights[name]
        attributes = {a.name: helper.get_attribute_value(a) for a in node.attribute}
        output = f"x{index}"
        if node.op_type == "Conv":
            kernel, pads = attributes["kernel_shape"], attributes.get("pads", [0, 0, 0, 0])
            assert pads[0] == pads[2] == 0 and attributes["strides"] == [1, 1] and attributes["dilations"] == [1, 1]
            if kernel[0] == KEEP + 1:
                state = len(states)
                states.append((channels, KEEP, bins))
                nodes.append(helper.make_node("Concat", [f"state{state}", inputs[0]], [f"full{state}"], axis=2))
                nodes.append(
                    helper.make_node(
                        "Slice",
                        [f"full{state}", constant("last", [-KEEP]), constant("end", [2**31 - 1]), constant("time", [2])],
                        [f"next{state}"],
                    )
                )
                inputs[0] = f"full{state}"
            else:
                assert kernel[0] == 1
            channels = weights[node.input[1]].dims[0]
            attributes.pop("auto_pad", None)
            attributes["pads"] = pads
        elif node.op_type == "MaxPool":
            time, freq = attributes["strides"]
            assert attributes["kernel_shape"] == [time, freq] and rows % time == 0
            rows, bins = rows // time, bins // freq
        else:
            assert node.op_type in ("LeakyRelu", "Max")
        nodes.append(helper.make_node(node.op_type, inputs, [output], **attributes))
        renamed[node.output[0]] = output

    assert (rows, bins) == (1, 1)
    sizes = [int(np.prod(s)) for s in states]
    split = [helper.make_node("Split", ["state", constant("sizes", sizes)], [f"flat{i}" for i in range(len(states))], axis=1)]
    for i, shape in enumerate(states):
        split.append(helper.make_node("Reshape", [f"flat{i}", constant(f"shape{i}", [1, *shape])], [f"state{i}"]))
    flat = constant("flat", [1, -1])
    join = [helper.make_node("Reshape", [f"next{i}", flat], [f"out{i}"]) for i in range(len(states))]
    join.append(helper.make_node("Concat", [f"out{i}" for i in range(len(states))], ["next_state"], axis=1))
    join.append(helper.make_node("Reshape", [renamed[body[-1].input[0]], constant("out_shape", [1, 96])], ["embedding"]))

    total = sum(sizes)
    graph = helper.make_graph(
        split + nodes + join,
        "openwakeword_embedding_stream",
        [
            helper.make_tensor_value_info("mel", TensorProto.FLOAT, [1, STEP, BINS, 1]),
            helper.make_tensor_value_info("state", TensorProto.FLOAT, [1, total]),
        ],
        [
            helper.make_tensor_value_info("embedding", TensorProto.FLOAT, [1, 96]),
            helper.make_tensor_value_info("next_state", TensorProto.FLOAT, [1, total]),
        ],
        list(used.values()),
    )
    model = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 13)], producer_name="omnix")
    model.ir_version = 7
    onnx.checker.check_model(model, full_check=True)
    return model


def session(path: Path) -> ort.InferenceSession:
    options = ort.SessionOptions()
    options.intra_op_num_threads = options.inter_op_num_threads = 1
    return ort.InferenceSession(str(path), options, providers=["CPUExecutionProvider"])


def stream(model: ort.InferenceSession, mel: np.ndarray) -> np.ndarray:
    """Отпечатки по кадрам mel [T, 32], группами по 8 с конца; первая неполная дополнена нулями."""
    mel = np.concatenate([np.zeros((-len(mel) % STEP, BINS), np.float32), mel]).astype(np.float32)
    state = np.zeros((1, model.get_inputs()[1].shape[1]), np.float32)
    result = []
    for at in range(0, len(mel), STEP):
        embedding, state = model.run(None, {"mel": mel[at : at + STEP].reshape(1, STEP, BINS, 1), "state": state})
        result.append(embedding[0])
    return np.stack(result)


def compare(chunks: int = 400) -> float:
    """Наибольшее расхождение с прежней сетью на шуме, тоне, тишине и резких перепадах."""
    window, light = session(SOURCE), session(TARGET)
    rng = np.random.default_rng(7)
    rows = 5 + STEP * (chunks - 1)
    loud = np.repeat(rng.uniform(-6, 6, (rows // 40 + 1, 1)), 40, axis=0)[:rows]
    mel = (loud + rng.normal(0, 1.5, (rows, BINS))).astype(np.float32)
    mel[rows // 3 : rows // 3 + 200] = 2.0
    got = stream(light, mel)
    worst = 0.0
    for chunk in range(chunks):
        end = 5 + STEP * chunk
        if end < WINDOW:
            continue
        want = window.run(None, {window.get_inputs()[0].name: mel[end - WINDOW : end].reshape(1, WINDOW, BINS, 1)})[0]
        worst = max(worst, float(np.abs(want.reshape(-1) - got[chunk]).max()))
    return worst


def word(chunks: int = 30) -> np.ndarray:
    """Слово из 30 гармоник 150 Гц — то же считает OwwPipelineInstrumentedTest.kt."""
    out = np.zeros(chunks * CHUNK, np.float32)
    for (t0, *a), (t1, *b) in zip(WORD, WORD[1:]):
        for i in range(t0 * 16, t1 * 16):
            loud, low, high = (x + (y - x) * (i / 16 - t0) / (t1 - t0) for x, y in zip(a, b))
            value = 0.0
            for f in range(150, 4501, 150):
                gain = 1 / (1 + ((f - low) / 100) ** 2) + 0.6 / (1 + ((f - high) / 100) ** 2)
                value += gain * math.sin(2 * math.pi * f * i / 16000)
            out[i] = math.floor(3000 * loud * value + 0.5)
    return out


def scores(samples: np.ndarray, light: bool) -> np.ndarray:
    """Скоры личной модели на каждом куске 80 мс, как в приложении; light — потоковая сеть, иначе прежняя."""
    mel, net, head = (session(p) for p in (ASSETS / "melspectrogram.onnx", TARGET if light else SOURCE,
                                           ASSETS / "omni_v0.5_owner.onnx"))
    sound = np.concatenate([np.zeros(WARMUP * CHUNK, np.float32), samples])
    state = np.zeros((1, net.get_inputs()[1].shape[1]), np.float32) if light else None
    rows, seen = np.zeros((0, BINS), np.float32), 0
    embeddings, result = [], []
    for at in range(0, len(sound) - CHUNK + 1, CHUNK):
        tail = sound[max(0, at - OVERLAP) : at + CHUNK]
        new = mel.run(None, {mel.get_inputs()[0].name: tail[None]})[0].reshape(-1, BINS) / 10 + 2
        seen += len(new)
        if light:
            group = np.concatenate([np.zeros((STEP - len(new), BINS), np.float32), new])
            embedding, state = net.run(None, {"mel": group.reshape(1, STEP, BINS, 1), "state": state})
        else:
            rows = np.concatenate([rows, new])[-WINDOW:]
            if seen >= WINDOW:
                embedding = net.run(None, {net.get_inputs()[0].name: rows.reshape(1, WINDOW, BINS, 1)})[0]
        if seen >= WINDOW:
            embeddings = [*embeddings[1 - FRAMES :], embedding.reshape(-1)]
        if at >= WARMUP * CHUNK:
            result.append(float(head.run(None, {head.get_inputs()[0].name: np.stack(embeddings)[None]})[0].item()))
    return np.array(result)


def recording(path: str) -> np.ndarray:
    with wave.open(path) as source:
        assert (source.getframerate(), source.getnchannels(), source.getsampwidth()) == (16000, 1, 2), path
        return np.frombuffer(source.readframes(source.getnframes()), "<i2").astype(np.float32)


if __name__ == "__main__":
    if "--golden" in sys.argv:
        print(", ".join(f"{s:.5f}f" for s in scores(word(), light=False)))
        sys.exit(0)
    if "--check" not in sys.argv:
        onnx.save(build(), TARGET)
    worst = compare()
    print(f"наибольшее расхождение с embedding_model.onnx: {worst:.2e}")
    for name in ["синтетическое слово", *(a for a in sys.argv[1:] if not a.startswith("--"))]:
        sound = recording(name) if name.endswith(".wav") else word()
        before, after = scores(sound, light=False), scores(sound, light=True)
        gap = float(np.abs(before - after).max())
        print(f"{name}: кусков {len(before)}, наибольший скор {before.max():.3f}, расхождение скоров {gap:.2e}")
        worst = max(worst, gap)
    sys.exit(0 if worst < 1e-3 else 1)
