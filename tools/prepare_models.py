#!/usr/bin/env python3
"""Создаёт изолированное окружение с согласованными CPU-версиями PyTorch и конвертирует модели."""
import os
import subprocess
import sys
import venv
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
ENV = TOOLS / "cache" / "venv"


def main():
    python = ENV / ("Scripts/python.exe" if os.name == "nt" else "bin/python")
    if not (ENV / "ready").exists():
        venv.create(ENV, with_pip=True, clear=True)
        pip = [str(python), "-m", "pip", "install", "--quiet"]
        # Torch и torchvision должны быть одной совместимой CPU-сборки.
        # Python 3.11 фиксируется в CI; локально требуется Python 3.11.
        subprocess.check_call(pip + [
            "torch==2.5.1+cpu", "torchvision==0.20.1+cpu",
            "--index-url", "https://download.pytorch.org/whl/cpu",
        ])
        subprocess.check_call(pip + ["onnx", "onnxruntime", "einops", "timm", "numpy"])
        (ENV / "ready").touch()
    subprocess.check_call([str(python), str(TOOLS / "fetch_models.py")])


if __name__ == "__main__":
    main()
