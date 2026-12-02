#!/usr/bin/env python3
"""布局自检：每个控件必须显式声明 android:layout_width / android:layout_height。

控件样式（style）里的 layout 属性不保证参与 LayoutParams 解析，缺了会在运行时抛
`InflateException: You must supply a layout_height attribute`。这个检查在打包前拦住它。
"""
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ANDROID = "{http://schemas.android.com/apk/res/android}"
REQUIRED = ("layout_width", "layout_height")


def check(path: Path) -> list[str]:
    problems: list[str] = []
    try:
        root = ET.parse(path).getroot()
    except ET.ParseError as e:
        return [f"{path}: XML 解析失败: {e}"]
    for el in root.iter():
        if not isinstance(el.tag, str):
            continue
        for attr in REQUIRED:
            if el.get(ANDROID + attr) is None:
                ident = el.get(ANDROID + "id") or el.get("style") or ""
                problems.append(f"{path}: <{el.tag}{' ' + ident if ident else ''}> 缺少 android:{attr}")
    return problems


def main() -> int:
    if len(sys.argv) < 2:
        print("用法: check-layouts.py <layout-dir> [...]", file=sys.stderr)
        return 2
    all_problems: list[str] = []
    for d in sys.argv[1:]:
        for f in sorted(Path(d).rglob("*.xml")):
            all_problems.extend(check(f))
    if all_problems:
        print("布局自检失败：", file=sys.stderr)
        for p in all_problems:
            print("  " + p, file=sys.stderr)
        return 1
    print(f"布局自检通过（{', '.join(sys.argv[1:])}）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
