import json
import re
from pathlib import Path
import requests

ASSETS_DIR = Path(__file__).resolve().parent
IMAGES_INDEX = ASSETS_DIR / "images.json"
CATALOG_PATH = ASSETS_DIR / "7.4.materials_catalog.json"
VI_API_URL = "https://gi.yatta.moe/api/v2/vi/material"


def norm(text: str) -> str:
    return re.sub(r"[^a-z0-9]+", " ", (text or "").lower()).strip()


def main():
    with IMAGES_INDEX.open("r", encoding="utf-8") as f:
        en_items = json.load(f).get("materials", {})

    r = requests.get(VI_API_URL, headers={"User-Agent": "Genshin-bot/1.0"}, timeout=30)
    r.raise_for_status()
    vi_items = r.json().get("data", {}).get("items", {})

    en_to_vi = {}
    for amber_id, info in en_items.items():
        vi_name = vi_items.get(str(amber_id), {}).get("name")
        en_name = info.get("name")
        if en_name and vi_name:
            en_to_vi[norm(en_name)] = vi_name

    with CATALOG_PATH.open("r", encoding="utf-8") as f:
        data = json.load(f)

    filled, still_null = 0, []
    for item in data.get("items", []):
        if item.get("name_vi"):
            continue
        vi = en_to_vi.get(norm(item.get("name_en", "")))
        if vi:
            item["name_vi"] = vi
            filled += 1
        else:
            still_null.append(item.get("name_en"))

    with CATALOG_PATH.open("w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)

    print(f"Đã điền mới: {filled} | Còn trống: {len(still_null)}")
    for m in still_null:
        print("  -", m)


if __name__ == "__main__":
    main()