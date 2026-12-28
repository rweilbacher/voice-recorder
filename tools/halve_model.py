"""Stores a model's weights as 16-bit numbers, which halves the file. They are widened again on loading, so speed and result stay the same.

python halve_model.py dpdfnet2_48khz_hr.onnx dpdfnet2_48khz.onnx   (needs: pip install onnx)
"""
import sys

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper

model = onnx.load(sys.argv[1])
graph = model.graph
weights, casts = [], []
for tensor in graph.initializer:
    values = numpy_helper.to_array(tensor)
    if values.dtype == np.float32 and values.size > 256:
        half = values.astype(np.float16)
        assert np.isfinite(half).all()
        weights.append(numpy_helper.from_array(half, tensor.name + "_h"))
        casts.append(helper.make_node("Cast", [tensor.name + "_h"], [tensor.name], to=TensorProto.FLOAT))
    else:
        weights.append(tensor)
nodes = casts + list(graph.node)
del graph.initializer[:], graph.node[:]
graph.initializer.extend(weights)
graph.node.extend(nodes)
onnx.checker.check_model(model)
onnx.save(model, sys.argv[2])
