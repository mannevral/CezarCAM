#!/usr/bin/env python3
"""Скачивает официальные веса, проверяет SHA-256 и конвертирует в ONNX (в assets приложения).

pip install torch onnx onnxruntime einops timm numpy
"""
import hashlib
import sys
import types
import urllib.request
from pathlib import Path

import numpy as np
import onnxruntime as ort
import torch
from torch import nn
from torch.nn import functional as F

ROOT = Path(__file__).resolve().parent.parent
CACHE = ROOT / "tools" / "cache"
ASSETS = ROOT / "ai_engine" / "src" / "main" / "assets" / "models"

ESRGAN = "https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/"
# Код сети SCUNet берётся из cszn/SCUNet (Apache-2.0), зафиксированный SHA-256 не даёт ему незаметно измениться.
FILES = {
    "realesr-general-x4v3.pth": (ESRGAN + "realesr-general-x4v3.pth",
        "8dc7edb9ac80ccdc30c3a5dca6616509367f05fbc184ad95b731f05bece96292"),
    "realesr-general-wdn-x4v3.pth": (ESRGAN + "realesr-general-wdn-x4v3.pth",
        "1641f8c4464b9f097c9fdda5589273713f67cf59f3d909e0bd688f0cee269dca"),
    "RealESRGAN_x2plus.pth": (
        "https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.1/RealESRGAN_x2plus.pth",
        "49fafd45f8fd7aa8d31ab2a22d14d91b536c34494a5cfe31eb5d89c2fa266abb"),
    "scunet_color_real_psnr.pth": (
        "https://github.com/cszn/KAIR/releases/download/v1.0/scunet_color_real_psnr.pth",
        "fa78899ba2caec9d235a900e91d96c689da71c42029230c2028b00f09f809c2e"),
    "network_scunet.py": (
        "https://raw.githubusercontent.com/cszn/SCUNet/main/models/network_scunet.py",
        "77aeefd31e37080db7f0bf46bca5efcecc800fcfddb502081340a10b2b949c60"),
}

ZOO = "https://media.githubusercontent.com/media/opencv/opencv_zoo/main/models/"
# Уже в формате ONNX, конвертация не нужна.
READY = {
    "pphumanseg.onnx": (ZOO + "human_segmentation_pphumanseg/human_segmentation_pphumanseg_2023mar.onnx",
        "552d8a984054e59b5d773d24b9b12022b22046ceb2bbc4c9aaeaceb36a9ddf24"),
    "yunet.onnx": (ZOO + "face_detection_yunet/face_detection_yunet_2023mar.onnx",
        "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4"),
}
FILES.update(READY)


def fetch(name):
    url, digest = FILES[name]
    path = CACHE / name
    if not path.exists():
        print("download", url)
        urllib.request.urlretrieve(url, path)
    actual = hashlib.sha256(path.read_bytes()).hexdigest()
    if actual != digest:
        path.unlink()
        sys.exit(f"SHA-256 не совпал для {name}: {actual}")
    return path


class Compact(nn.Module):
    """SRVGGNetCompact из Real-ESRGAN (BSD-3-Clause, (c) 2021 Xintao Wang)."""

    def __init__(self, feat=64, convs=32, scale=4):
        super().__init__()
        self.scale = scale
        body = [nn.Conv2d(3, feat, 3, 1, 1), nn.PReLU(num_parameters=feat)]
        for _ in range(convs):
            body += [nn.Conv2d(feat, feat, 3, 1, 1), nn.PReLU(num_parameters=feat)]
        body.append(nn.Conv2d(feat, 3 * scale * scale, 3, 1, 1))
        self.body = nn.ModuleList(body)
        self.upsampler = nn.PixelShuffle(scale)

    def forward(self, x):
        out = x
        for layer in self.body:
            out = layer(out)
        return self.upsampler(out) + F.interpolate(x, scale_factor=self.scale, mode="nearest")


class Dense(nn.Module):
    def __init__(self):
        super().__init__()
        for i in range(5):
            setattr(self, f"conv{i + 1}", nn.Conv2d(64 + 32 * i, 32 if i < 4 else 64, 3, 1, 1))

    def forward(self, x):
        parts = [x]
        for i in range(1, 5):
            parts.append(F.leaky_relu(getattr(self, f"conv{i}")(torch.cat(parts, 1)), 0.2))
        return self.conv5(torch.cat(parts, 1)) * 0.2 + x


class Block(nn.Module):
    def __init__(self):
        super().__init__()
        self.rdb1, self.rdb2, self.rdb3 = Dense(), Dense(), Dense()

    def forward(self, x):
        return self.rdb3(self.rdb2(self.rdb1(x))) * 0.2 + x


class RRDB(nn.Module):
    """RRDBNet x2plus из Real-ESRGAN (BSD-3-Clause, (c) 2021 Xintao Wang)."""

    def __init__(self):
        super().__init__()
        self.conv_first = nn.Conv2d(12, 64, 3, 1, 1)
        self.body = nn.Sequential(*[Block() for _ in range(23)])
        self.conv_body = nn.Conv2d(64, 64, 3, 1, 1)
        self.conv_up1 = nn.Conv2d(64, 64, 3, 1, 1)
        self.conv_up2 = nn.Conv2d(64, 64, 3, 1, 1)
        self.conv_hr = nn.Conv2d(64, 64, 3, 1, 1)
        self.conv_last = nn.Conv2d(64, 3, 3, 1, 1)

    def forward(self, x):
        feat = self.conv_first(F.pixel_unshuffle(x, 2))
        feat = feat + self.conv_body(self.body(feat))
        for up in (self.conv_up1, self.conv_up2):
            feat = F.leaky_relu(up(F.interpolate(feat, scale_factor=2, mode="nearest")), 0.2)
        return self.conv_last(F.leaky_relu(self.conv_hr(feat), 0.2))


def export(model, size, out, dynamic):
    model.eval()
    x = torch.rand(1, 3, size, size)
    axes = {"input": {2: "h", 3: "w"}, "output": {2: "h", 3: "w"}} if dynamic else None
    torch.onnx.export(model, x, str(out), input_names=["input"], output_names=["output"],
                      dynamic_axes=axes, opset_version=17, dynamo=False)
    # Сверяем ONNX с PyTorch, иначе в APK может попасть сломанный граф.
    with torch.no_grad():
        expected = model(x).numpy()
    got = ort.InferenceSession(str(out), providers=["CPUExecutionProvider"]).run(None, {"input": x.numpy()})[0]
    error = float(np.abs(expected - got).max())
    assert error < 1e-2, f"{out.name}: расхождение {error}"
    print(f"{out.name}: {out.stat().st_size / 1e6:.1f} МБ, макс. расхождение {error:.2e}")


def main():
    CACHE.mkdir(parents=True, exist_ok=True)
    ASSETS.mkdir(parents=True, exist_ok=True)
    for name in ("general", "general-wdn"):
        state = torch.load(fetch(f"realesr-{name}-x4v3.pth"), map_location="cpu", weights_only=True)
        model = Compact()
        model.load_state_dict(state["params"], strict=True)
        export(model, 64, ASSETS / f"realesr-{name}-x4v3.onnx", dynamic=True)

    rrdb = RRDB()
    rrdb.load_state_dict(torch.load(fetch("RealESRGAN_x2plus.pth"), map_location="cpu",
                                    weights_only=True)["params_ema"], strict=True)
    export(rrdb, 192, ASSETS / "realesrgan-x2plus.onnx", dynamic=False)

    for name in READY:
        (ASSETS / name).write_bytes(fetch(name).read_bytes())

    fetch("network_scunet.py")
    sys.path.insert(0, str(CACHE))
    # thop импортируется в файле сети только для подсчёта операций, нам он не нужен.
    sys.modules.setdefault("thop", types.SimpleNamespace(profile=None))
    from network_scunet import SCUNet
    scunet = SCUNet(in_nc=3, config=[4] * 7, dim=64)
    scunet.load_state_dict(torch.load(fetch("scunet_color_real_psnr.pth"), map_location="cpu",
                                      weights_only=True), strict=True)
    export(scunet, 256, ASSETS / "scunet-real-psnr.onnx", dynamic=False)


if __name__ == "__main__":
    main()
