#!/usr/bin/env python3
"""Создаёт изолированное окружение с согласованными CPU-версиями PyTorch и конвертирует модели."""
import os
import subprocess
import venv
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
ENV = TOOLS / "cache" / "venv"
READY = ENV / "ready"
# Проверенная совместимая пара: torchvision 0.20.1 собрана для torch 2.5.1.
TORCH_PACKAGES = ["torch==2.5.1+cpu", "torchvision==0.20.1+cpu"]
TORCH_INDEX = "https://download.pytorch.org/whl/cpu"
ENV_SIGNATURE = "\n".join(TORCH_PACKAGES) + "\n"


def main():
    python = ENV / ("Scripts/python.exe" if os.name == "nt" else "bin/python")
    if not READY.exists() or READY.read_text(encoding="utf-8") != ENV_SIGNATURE:
        # Пересоздаём окружение, если версии изменились или маркер остался от старой сборки.
        venv.create(ENV, with_pip=True, clear=True)
        pip = [str(python), "-m", "pip", "install", "--quiet"]
        subprocess.check_call(pip + TORCH_PACKAGES + ["--index-url", TORCH_INDEX])
        subprocess.check_call(pip + ["onnx", "onnxruntime", "einops", "timm", "numpy"])
        READY.write_text(ENV_SIGNATURE, encoding="utf-8")
    subprocess.check_call([str(python), str(TOOLS / "fetch_models.py")])


if __name__ == "__main__":
    main()
