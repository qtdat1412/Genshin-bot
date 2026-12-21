"""
Tạo 7.Assets/images.json từ Project Amber (gi.yatta.moe).
Chỉ lưu LINK ảnh icon, không tải ảnh về.

Cách chạy:
    & "$env:LOCALAPPDATA\Programs\Python\Python312\python.exe" 7.Assets\7.6.build_image_index.py
"""
import json
from pathlib import Path
import requests

API_URL = "https://gi.yatta.moe/api/v2/en/material"
ICON_BASE = "https://gi.yatta.moe/assets/UI"
OUTPUT_PATH = Path(__file__).resolve().parent / "images.json"


def main():
    headers = {"User-Agent": "Genshin-bot-indexer/1.0"}
    print("Đang tải danh sách nguyên liệu từ Project Amber...")
    r = requests.get(API_URL, headers=headers, timeout=30)
    r.raise_for_status()
    payload = r.json()

    items = payload.get("data", {}).get("items", {})
    result = {"materials": {}}

    for item_id, info in items.items():
        icon = info.get("icon")
        if not icon:
            continue
        result["materials"][str(item_id)] = {
            "name": info.get("name", ""),
            "type": info.get("type", ""),
            "icon": f"{ICON_BASE}/{icon}.png",
        }

    OUTPUT_PATH.parent.mkdir(parents=True, exist_ok=True)
    with OUTPUT_PATH.open("w", encoding="utf-8") as f:
        json.dump(result, f, ensure_ascii=False, indent=2)

    print(f"Xong! Đã lưu {len(result['materials'])} mục vào {OUTPUT_PATH}")


if __name__ == "__main__":
    main()
    