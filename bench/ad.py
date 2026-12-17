"""Export MLPerf Tiny's anomaly-detection model (AD01) and real input for the benchmark.

The model is the int8 reference model MLCommons ships for MLPerf Tiny, not one
trained here; the input is the ToyCar clip the reference submission carries
(DCASE 2020 Task 2 audio as 200 frames of 128 log-mel energies, float32). Both
are fetched from mlcommons/tiny at a pinned commit and checked by SHA-256.

As the reference submission does, each input is 5 consecutive frames (640
values), quantized with the model's input scale and zero point
(QuantizeFloatToInt8 in benchmark/util/quantization_helpers.h), and the anomaly
score is the mean squared error between the dequantized output and the float
input. The clip gives 196 windows.

Writes into OUT (default build/bench/ad):

  ad01_int8.tflite, clip.bin   the fetched files
  model.json                   per layer: int8 weights, int32 bias, scales, zero
                               points, activation; the int8 inputs; the TFLite
                               interpreter's outputs with its default and its
                               reference kernels; the anomaly score per window
  model.h                      the same as C arrays, for bench/golden.cc

Run by bench/run.sh with pinned package versions.
"""
import hashlib
import json
import pathlib
import sys
import urllib.request

import numpy as np
import tensorflow as tf
from tensorflow.lite.python import schema_py_generated as schema

COMMIT = "4addd0fa08d216e20637637874e084895f289da4"
BASE = f"https://raw.githubusercontent.com/mlcommons/tiny/{COMMIT}/benchmark"
FILES = {
    "ad01_int8.tflite": (
        f"{BASE}/training/anomaly_detection/trained_models/ad01_int8.tflite",
        "87cf24194ef93d1d9b11a591d805526b98008e351655d29883c825c9c106ba24"),
    "clip.bin": (
        f"{BASE}/reference_submissions/anomaly_detection/datasets/dcase01/"
        "normal_id_01_00000000_hist_librosa.bin",
        "31bc130d27e3732e1c09db946ccc7bfa130f98739bcd90cfa39d590f61f4d6fa"),
}
FRAME, FRAMES = 128, 5  # micro_model_settings.h: kFeatureSliceSize, kFeatureSliceCount
OUT = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "build/bench/ad")


def fetch(name):
    url, sha = FILES[name]
    path = OUT / name
    if not path.exists() or hashlib.sha256(path.read_bytes()).hexdigest() != sha:
        data = urllib.request.urlopen(url, timeout=60).read()
        got = hashlib.sha256(data).hexdigest()
        if got != sha:
            sys.exit(f"{name}: SHA-256 {got}, expected {sha}")
        path.write_bytes(data)
    return path.read_bytes()


def activations(tflite):
    """Fused activation of each FULLY_CONNECTED operator, in execution order."""
    m = schema.ModelT.InitFromPackedBuf(tflite, 0)
    names = {v: k for k, v in vars(schema.ActivationFunctionType).items() if not k.startswith("_")}
    g = m.subgraphs[0]
    acts = []
    for op in g.operators:
        code = m.operatorCodes[op.opcodeIndex]
        builtin = max(code.builtinCode, code.deprecatedBuiltinCode)
        if builtin != schema.BuiltinOperator.FULLY_CONNECTED:
            sys.exit(f"operator {builtin} is not FULLY_CONNECTED")
        acts.append(names[op.builtinOptions.fusedActivationFunction])
    return acts


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    tflite = fetch("ad01_int8.tflite")
    clip = np.frombuffer(fetch("clip.bin"), dtype="<f4")
    assert clip.size % FRAME == 0
    n_frames = clip.size // FRAME
    windows = np.stack([clip[i * FRAME:(i + FRAMES) * FRAME]
                        for i in range(n_frames - FRAMES + 1)])

    acts = activations(tflite)
    assert set(acts) <= {"NONE", "RELU"}, acts
    # Without the default delegate, so the operators are the model's own.
    interp = tf.lite.Interpreter(
        model_content=tflite,
        experimental_op_resolver_type=tf.lite.experimental.OpResolverType.BUILTIN_WITHOUT_DEFAULT_DELEGATES)
    interp.allocate_tensors()
    tensors = {t["index"]: t for t in interp.get_tensor_details()}
    ops = interp._get_ops_details()
    assert len(ops) == len(acts) and all(op["op_name"] == "FULLY_CONNECTED" for op in ops), ops

    def quant(t):
        q = t["quantization_parameters"]
        return [float(s) for s in q["scales"]], [int(z) for z in q["zero_points"]]

    layers = []
    for op, act in zip(ops, acts):
        inp, w, b = (tensors[i] for i in op["inputs"])
        out = tensors[op["outputs"][0]]
        (in_s,), (in_z,) = quant(inp)
        w_s, w_z = quant(w)
        (out_s,), (out_z,) = quant(out)
        weights = interp.get_tensor(w["index"])
        bias = interp.get_tensor(b["index"])
        assert weights.dtype == np.int8 and bias.dtype == np.int32
        assert all(z == 0 for z in w_z) and len(w_s) in (1, weights.shape[0])
        # A per-tensor weight scale (AD01's first layer) is the per-channel case with
        # every channel's scale equal: TFLM's per-tensor kernel applies the same
        # MultiplyByQuantizedMultiplier with the one multiplier to every output.
        per_tensor = len(w_s) == 1
        w_s = w_s * weights.shape[0] if per_tensor else w_s
        layers.append({
            "input_scale": in_s, "input_zero_point": in_z,
            "weight_scales": w_s,
            "output_scale": out_s, "output_zero_point": out_z,
            "shape": list(weights.shape),
            "weights": weights.flatten().tolist(),
            "bias": bias.tolist(),
            "relu": act == "RELU",
            "per_tensor": per_tensor,
        })

    i_det, o_det = interp.get_input_details()[0], interp.get_output_details()[0]
    in_scale, in_zp = i_det["quantization"]
    out_scale, out_zp = o_det["quantization"]
    # QuantizeFloatToInt8: float division, C round() (half away from zero), clamp.
    q = np.trunc(windows / np.float32(in_scale) + np.copysign(np.float32(0.5), windows))
    q_in = np.clip(q.astype(np.int64) + in_zp, -128, 127).astype(np.int8)

    def run(resolver):
        it = tf.lite.Interpreter(model_content=tflite, experimental_op_resolver_type=resolver)
        it.allocate_tensors()
        i, o = it.get_input_details()[0], it.get_output_details()[0]
        out = []
        for row in q_in:
            it.set_tensor(i["index"], row[None, :])
            it.invoke()
            out.append(it.get_tensor(o["index"])[0].copy())
        return np.array(out)

    outputs = run(tf.lite.experimental.OpResolverType.AUTO)
    reference = run(tf.lite.experimental.OpResolverType.BUILTIN_REF)
    # calculate_result: mean of (dequantized output - float input)^2.
    deq = (outputs.astype(np.float32) - np.float32(out_zp)) * np.float32(out_scale)
    score = np.mean((deq - windows) ** 2, axis=1)

    write_header(OUT / "model.h", layers, q_in, outputs, reference)
    json.dump({
        "source": f"github.com/mlcommons/tiny@{COMMIT}",
        "versions": {"tensorflow": tf.__version__, "numpy": np.__version__},
        "layers": layers,
        "inputs": q_in.tolist(),
        "interpreter_outputs": outputs.tolist(),
        "interpreter_reference_outputs": reference.tolist(),
        "anomaly_score": score.tolist(),
    }, open(OUT / "model.json", "w"))
    params = sum(len(l["weights"]) + len(l["bias"]) for l in layers)
    print(f"AD01: {len(layers)} layers, {params} parameters; {len(q_in)} windows; "
          f"default and reference kernels differ on {int((outputs != reference).any(1).sum())}; "
          f"anomaly score mean {score.mean():.3f}, min {score.min():.3f}, max {score.max():.3f}")


def write_header(path, layers, inputs, outputs, reference):
    def arr(ctype, name, values):
        body = ",".join(str(int(v)) for v in values)
        return f"static const {ctype} {name}[{len(values)}] = {{{body}}};\n"

    def floats(name, values):
        body = ",".join(f"{float(v).hex()}f" for v in values)
        return f"static const float {name}[{len(values)}] = {{{body}}};\n"

    h = ["// Generated by bench/ad.py from MLPerf Tiny's ad01_int8.tflite. Do not edit.\n",
         "#include <stdint.h>\n",
         f"#define MODEL_TESTS {len(inputs)}\n",
         "#define MODEL_LAYER_LIST(X) " + " ".join(f"X({i})" for i in range(1, len(layers) + 1)) + "\n"]
    for i, l in enumerate(layers, 1):
        out_c, in_c = l["shape"]
        h.append(f"#define L{i}_IN {in_c}\n#define L{i}_OUT {out_c}\n")
        h.append(f"#define L{i}_RELU {1 if l['relu'] else 0}\n")
        h.append(f"static const float L{i}_INPUT_SCALE = {l['input_scale'].hex()}f;\n")
        h.append(f"static const float L{i}_OUTPUT_SCALE = {l['output_scale'].hex()}f;\n")
        h.append(f"static const int32_t L{i}_INPUT_ZP = {l['input_zero_point']};\n")
        h.append(f"static const int32_t L{i}_OUTPUT_ZP = {l['output_zero_point']};\n")
        h.append(floats(f"L{i}_WEIGHT_SCALES", l["weight_scales"]))
        h.append(arr("int8_t", f"L{i}_WEIGHTS", l["weights"]))
        h.append(arr("int32_t", f"L{i}_BIAS", l["bias"]))
    h.append(arr("int8_t", "TEST_INPUTS", inputs.flatten()))
    h.append(arr("int8_t", "INTERPRETER_OUTPUTS", outputs.flatten()))
    h.append(arr("int8_t", "INTERPRETER_REFERENCE_OUTPUTS", reference.flatten()))
    path.write_text("".join(h))


if __name__ == "__main__":
    main()
