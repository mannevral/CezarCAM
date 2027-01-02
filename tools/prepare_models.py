#!/usr/bin/env python3
"""Создаёт изолированное окружение с согласованными CPU-версиями PyTorch и конвертирует модели."""
import os
import subprocess
import venv
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
ENV = TOOLS / "cache" / "venv"
READY = ENV / "ready"

# torchvision 0.20.1 собрана для torch 2.5.1.
TORCH_PACKAGES = ["torch==2.5.1+cpu", "torchvision==0.20.1+cpu"]
TORCH_INDEX = "https://download.pytorch.org/whl/cpu"
ENV_SIGNATURE = "\n".join(TORCH_PACKAGES) + "\n"


def run(*args):
    subprocess.check_call(list(args))


def environment_is_valid(python):
    """Проверяет не только маркер, но и фактическую загрузку torchvision ops."""
    check = (
        "import torch, torchvision; "
        "assert torch.__version__.startswith('2.5.1'), torch.__version__; "
        "assert torchvision.__version__.startswith('0.20.1'), torchvision.__version__; "
        "from torchvision.ops import nms; "
        "assert callable(nms)"
    )
    return subprocess.call([str(python), "-c", check], stdout=subprocess.DEVNULL,
                           stderr=subprocess.DEVNULL) == 0


def main():
    python = ENV / ("Scripts/python.exe" if os.name == "nt" else "bin/python")
    signature_matches = READY.exists() and READY.read_text(encoding="utf-8") == ENV_SIGNATURE

    if not signature_matches or not environment_is_valid(python):
        # Удаляем старое окружение целиком: маркер ready не должен скрывать несовместимые пакеты.
        venv.create(ENV, with_pip=True, clear=True)
        pip = [str(python), "-m", "pip", "install", "--quiet"]

        # Ставим согласованную пару из официального CPU-индекса PyTorch.
        run(*pip, "--index-url", TORCH_INDEX, *TORCH_PACKAGES)

        # Остальные зависимости устанавливаются отдельно и не должны заменять torch/torchvision.
        run(*pip, "onnx", "onnxruntime", "einops", "timm", "numpy")

        if not environment_is_valid(python):
            raise RuntimeError(
                "PyTorch/TorchVision не прошли проверку совместимости "
                "(ожидались torch 2.5.1+cpu и torchvision 0.20.1+cpu)"
            )

        READY.write_text(ENV_SIGNATURE, encoding="utf-8")

    run(str(python), str(TOOLS / "fetch_models.py"))


if __name__ == "__main__":
    main()
