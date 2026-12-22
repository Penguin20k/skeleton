"""Вшивает classes.dex в plugin.py как DEX_BASE64 -> build/plugin/skeleton.plugin.

python3 loader/build.py [путь_к_classes.dex]
"""
import base64
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PLACEHOLDER = 'DEX_BASE64 = ""'


def main():
    dex_path = Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "build/dex/classes.dex"
    dex = dex_path.read_bytes()
    if dex[:4] != b"dex\n":
        sys.exit(f"Not a DEX file: {dex_path}")

    source = (ROOT / "loader/plugin.py").read_text(encoding="utf-8")
    if source.count("\n" + PLACEHOLDER + "\n") != 1:
        sys.exit("DEX_BASE64 placeholder not found in plugin.py")
    encoded = base64.b64encode(dex).decode("ascii")
    result = source.replace("\n" + PLACEHOLDER + "\n", f'\nDEX_BASE64 = "{encoded}"\n')

    compile(result, "skeleton.plugin", "exec")
    output = ROOT / "build/plugin/skeleton.plugin"
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(result, encoding="utf-8")
    print(f"OK: {output} ({len(dex)} bytes DEX)")


if __name__ == "__main__":
    main()
