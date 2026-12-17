"""Exports SegFormer-B0 (ADE20K) as a small ONNX model that tells, for each cell of the picture, how likely it is
to be sky, water, sand or a light source.

Input  "image":  float32 [1, 3, 384, 384], RGB, ImageNet-normalised.
Output "groups": float32 [1, 4, 96, 96], probability of each group per cell (sum of its ADE20K classes):
                 0 sky, 1 water (sea, water, river, lake, swimming pool, waterfall), 2 sand,
                 3 light source (lamp, light, chandelier, streetlight, sconce).

Usage: python export_sky_model.py OUT.onnx [--random]   (--random: untrained weights, for testing the export)
"""
import sys

import torch
from transformers import SegformerConfig, SegformerForSemanticSegmentation

SIZE = 384
GROUPS = [
    ["sky"],
    ["sea", "water", "river", "lake", "swimming pool", "waterfall"],
    ["sand"],
    ["lamp", "light", "chandelier", "streetlight", "sconce"],
]
# ADE20K (SceneParsing 150) indices of the same classes, used for the untrained test model.
FALLBACK = [[2], [26, 21, 60, 128, 109, 113], [46], [36, 82, 85, 87, 134]]


class Groups(torch.nn.Module):
    def __init__(self, model, groups):
        super().__init__()
        self.model = model
        self.groups = [torch.tensor(g, dtype=torch.long) for g in groups]

    def forward(self, image):
        p = torch.softmax(self.model(pixel_values=image).logits, dim=1)  # [1, 150, H/4, W/4]
        return torch.stack([p.index_select(1, g).sum(dim=1) for g in self.groups], dim=1)


def indices(model):
    by_name = {}
    for i, name in model.config.id2label.items():
        for part in str(name).split(","):
            by_name.setdefault(part.strip().lower(), int(i))
    out = []
    for group in GROUPS:
        ids = []
        for name in group:
            if name not in by_name:
                raise SystemExit("ADE20K class not found: " + name)
            ids.append(by_name[name])
        out.append(ids)
    return out


def main():
    out = sys.argv[1]
    if "--random" in sys.argv:
        config = SegformerConfig(num_labels=150, hidden_sizes=[32, 64, 160, 256], depths=[2, 2, 2, 2],
                                 num_attention_heads=[1, 2, 5, 8], decoder_hidden_size=256)
        model = SegformerForSemanticSegmentation(config)
        groups = FALLBACK
    else:
        model = SegformerForSemanticSegmentation.from_pretrained("nvidia/segformer-b0-finetuned-ade-512-512")
        groups = indices(model)
        print("groups", groups)
        assert groups[0] == [2], groups
    model.eval()
    net = Groups(model, groups).eval()
    dummy = torch.zeros(1, 3, SIZE, SIZE)
    fp32 = out + ".fp32.onnx"
    torch.onnx.export(net, (dummy,), fp32, input_names=["image"], output_names=["groups"], opset_version=17,
                      dynamo=False)
    # Weights of the attention and MLP layers to 8 bits (the convolutions stay float): about half the size.
    from onnxruntime.quantization import QuantType, quantize_dynamic
    quantize_dynamic(fp32, out, op_types_to_quantize=["MatMul"], weight_type=QuantType.QInt8)

    import numpy as np
    import onnxruntime as ort
    s = ort.InferenceSession(out)
    y = s.run(None, {"image": np.zeros((1, 3, SIZE, SIZE), np.float32)})[0]
    print("output", y.shape, float(y.min()), float(y.max()))
    assert y.shape == (1, len(GROUPS), SIZE // 4, SIZE // 4), y.shape


if __name__ == "__main__":
    main()
