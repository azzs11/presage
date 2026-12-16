"""Train, convert and export the benchmark network.

A 64-32-10 MLP on scikit-learn's bundled 8x8 digits (no download), trained with a
fixed seed, converted by the TFLite converter to full int8, then exported:

  build/bench/model.tflite   the converted model
  build/bench/model.json     per layer: int8 weights, int32 bias, input/weight/output
                             scales and zero points, activation range; the test
                             set's int8 inputs; and the TFLite interpreter's int8
                             outputs for every test image, with its default
                             (optimized) kernels and with its reference kernels
  build/bench/model.h        the same as C arrays, for bench/golden.cc (scales as
                             exact hex float literals)

Run by bench/run.sh with pinned package versions.
"""
import json
import pathlib
import sys

import numpy as np
import tensorflow as tf
from sklearn.datasets import load_digits
from sklearn.model_selection import train_test_split

SEED = 0
OUT = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "build/bench")


def main():
    tf.keras.utils.set_random_seed(SEED)
    tf.config.experimental.enable_op_determinism()

    digits = load_digits()
    x = (digits.data / 16.0).astype(np.float32)
    y = digits.target.astype(np.int64)
    x_train, x_test, y_train, y_test = train_test_split(
        x, y, test_size=0.2, random_state=SEED, stratify=y)

    model = tf.keras.Sequential([
        tf.keras.Input(shape=(64,)),
        tf.keras.layers.Dense(32, activation="relu"),
        tf.keras.layers.Dense(10),
    ])
    model.compile(optimizer=tf.keras.optimizers.Adam(1e-2),
                  loss=tf.keras.losses.SparseCategoricalCrossentropy(from_logits=True),
                  metrics=["accuracy"])
    model.fit(x_train, y_train, epochs=60, batch_size=64, verbose=0, shuffle=True)
    float_acc = model.evaluate(x_test, y_test, verbose=0)[1]

    def representative():
        for i in range(len(x_train)):
            yield [x_train[i:i + 1]]

    conv = tf.lite.TFLiteConverter.from_keras_model(model)
    conv.optimizations = [tf.lite.Optimize.DEFAULT]
    conv.representative_dataset = representative
    conv.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS_INT8]
    conv.inference_input_type = tf.int8
    conv.inference_output_type = tf.int8
    tflite = conv.convert()
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "model.tflite").write_bytes(tflite)

    interp = tf.lite.Interpreter(model_content=tflite)
    interp.allocate_tensors()
    tensors = {t["index"]: t for t in interp.get_tensor_details()}
    ops = [op for op in interp._get_ops_details() if op["op_name"] == "FULLY_CONNECTED"]
    assert len(ops) == 2, [op["op_name"] for op in interp._get_ops_details()]

    def quant(t):
        q = t["quantization_parameters"]
        return [float(s) for s in q["scales"]], [int(z) for z in q["zero_points"]]

    layers = []
    for op in ops:
        inp, w, b = (tensors[i] for i in op["inputs"])
        out = tensors[op["outputs"][0]]
        in_s, in_z = quant(inp)
        w_s, w_z = quant(w)
        out_s, out_z = quant(out)
        b_s, _ = quant(b)
        weights = interp.get_tensor(w["index"])
        bias = interp.get_tensor(b["index"])
        assert weights.dtype == np.int8 and bias.dtype == np.int32
        assert all(z == 0 for z in w_z)
        layers.append({
            "input_scale": in_s[0], "input_zero_point": in_z[0],
            "weight_scales": w_s,
            "output_scale": out_s[0], "output_zero_point": out_z[0],
            "bias_scales": b_s,
            "shape": list(weights.shape),
            "weights": weights.flatten().tolist(),
            "bias": bias.tolist(),
            "relu": op is ops[0],
        })

    inp = interp.get_input_details()[0]
    s, z = inp["quantization"]
    q_test = np.clip(np.round(x_test / s) + z, -128, 127).astype(np.int8)

    def run(resolver):
        it = tf.lite.Interpreter(model_content=tflite, experimental_op_resolver_type=resolver)
        it.allocate_tensors()
        i, o = it.get_input_details()[0], it.get_output_details()[0]
        out = []
        for row in q_test:
            it.set_tensor(i["index"], row[None, :])
            it.invoke()
            out.append(it.get_tensor(o["index"])[0].tolist())
        return out

    # The default resolver (optimized kernels, with XNNPACK) and TFLite's reference kernels.
    outputs = run(tf.lite.experimental.OpResolverType.AUTO)
    reference_outputs = run(tf.lite.experimental.OpResolverType.BUILTIN_REF)
    int8_acc = float(np.mean(np.argmax(np.array(outputs), axis=1) == y_test))

    write_header(OUT / "model.h", layers, q_test, y_test, outputs, reference_outputs)
    json.dump({
        "seed": SEED,
        "versions": {"tensorflow": tf.__version__, "numpy": np.__version__},
        "float_test_accuracy": float(float_acc),
        "int8_test_accuracy": int8_acc,
        "layers": layers,
        "test_inputs": q_test.tolist(),
        "test_labels": y_test.tolist(),
        "interpreter_outputs": outputs,
        "interpreter_reference_outputs": reference_outputs,
    }, open(OUT / "model.json", "w"))
    print(f"test accuracy: float {float_acc:.4f}, int8 {int8_acc:.4f}; "
          f"weight scales per layer: {[len(l['weight_scales']) for l in layers]}")


def write_header(path, layers, inputs, labels, outputs, reference_outputs):
    def arr(ctype, name, values):
        body = ",".join(str(int(v)) for v in values)
        return f"static const {ctype} {name}[{len(values)}] = {{{body}}};\n"

    def floats(name, values):
        body = ",".join(f"{float(v).hex()}f" for v in values)
        return f"static const float {name}[{len(values)}] = {{{body}}};\n"

    h = ["// Generated by bench/model.py from build/bench/model.tflite. Do not edit.\n",
         "#include <stdint.h>\n",
         f"#define MODEL_TESTS {len(inputs)}\n",
         "#define MODEL_HAS_LABELS 1\n",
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
    h.append(arr("int8_t", "TEST_INPUTS", [v for row in inputs for v in row]))
    h.append(arr("uint8_t", "TEST_LABELS", labels))
    h.append(arr("int8_t", "INTERPRETER_OUTPUTS", [v for row in outputs for v in row]))
    h.append(arr("int8_t", "INTERPRETER_REFERENCE_OUTPUTS",
                 [v for row in reference_outputs for v in row]))
    path.write_text("".join(h))


if __name__ == "__main__":
    main()
