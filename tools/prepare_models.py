#!/usr/bin/env python3
"""Запускается самой Gradle-сборкой: ставит нужные пакеты в отдельное окружение и вызывает fetch_models.py."""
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
        # Сначала маленькая CPU-сборка torch, при неудаче обычная из PyPI.
        if subprocess.call(pip + ["torch==2.16.0", "--index-url", "https://download.pytorch.org/whl/cpu"]):
            subprocess.check_call(pip + ["torch==2.16.0"])
        subprocess.check_call(pip + ["onnx", "onnxruntime", "einops", "timm", "numpy"])
        (ENV / "ready").touch()
    subprocess.check_call([str(python), str(TOOLS / "fetch_models.py")])


if __name__ == "__main__":
    main()
