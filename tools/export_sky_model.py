"""Exports SegFormer-B0 (ADE20K) as a small ONNX model that returns the sky probability of each cell.

Input  "image": float32 [1, 3, 384, 384], RGB, ImageNet-normalised.
Output "sky":   float32 [1, 96, 96], probability that the cell is sky (ADE20K class 2).

Usage: python export_sky_model.py OUT.onnx [--random]   (--random: untrained weights, for testing the export)
"""
import sys

import torch
from transformers import SegformerConfig, SegformerForSemanticSegmentation

SIZE = 384
SKY = 2  # ADE20K: 0 wall, 1 building, 2 sky


class Sky(torch.nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, image):
        logits = self.model(pixel_values=image).logits  # [1, 150, H/4, W/4]
        return torch.softmax(logits, dim=1)[:, SKY]


def main():
    out = sys.argv[1]
    if "--random" in sys.argv:
        config = SegformerConfig(num_labels=150, hidden_sizes=[32, 64, 160, 256], depths=[2, 2, 2, 2],
                                 num_attention_heads=[1, 2, 5, 8], decoder_hidden_size=256)
        model = SegformerForSemanticSegmentation(config)
    else:
        model = SegformerForSemanticSegmentation.from_pretrained("nvidia/segformer-b0-finetuned-ade-512-512")
        assert model.config.id2label[SKY] == "sky", model.config.id2label[SKY]
    model.eval()
    sky = Sky(model).eval()
    dummy = torch.zeros(1, 3, SIZE, SIZE)
    fp32 = out + ".fp32.onnx"
    torch.onnx.export(sky, (dummy,), fp32, input_names=["image"], output_names=["sky"], opset_version=17,
                      dynamo=False)
    # Weights of the attention and MLP layers to 8 bits (the convolutions stay float): about a quarter the size.
    from onnxruntime.quantization import QuantType, quantize_dynamic
    quantize_dynamic(fp32, out, op_types_to_quantize=["MatMul"], weight_type=QuantType.QInt8)

    import numpy as np
    import onnxruntime as ort
    s = ort.InferenceSession(out)
    y = s.run(None, {"image": np.zeros((1, 3, SIZE, SIZE), np.float32)})[0]
    print("output", y.shape, float(y.min()), float(y.max()))
    assert y.shape == (1, SIZE // 4, SIZE // 4), y.shape


if __name__ == "__main__":
    main()
