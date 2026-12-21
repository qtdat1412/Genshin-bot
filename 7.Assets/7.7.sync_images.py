"""
Đối chiếu images.json với 7.3.wood_catalog.json & 7.4.materials_catalog.json,
tự sửa các name_en bị sai chính tả, tải ảnh .png song song về 7.2.trees/ và 7.1.materials/,
đồng thời cập nhật icon_url & icon_local.
"""
from concurrent.futures import ThreadPoolExecutor, as_completed
import json
from pathlib import Path
import re
import threading
import requests

ASSETS_DIR = Path(__file__).resolve().parent
IMAGES_INDEX = ASSETS_DIR / "images.json"
MAX_WORKERS = 8

TARGETS = [
    {
        "catalog": ASSETS_DIR / "7.3.wood_catalog.json",
        "out_dir": ASSETS_DIR / "7.2.trees",
        "rel_prefix": "7.2.trees",
    },
    {
        "catalog": ASSETS_DIR / "7.4.materials_catalog.json",
        "out_dir": ASSETS_DIR / "7.1.materials",
        "rel_prefix": "7.1.materials",
    },
]

# Sửa tự động các mục sai tên tiếng Anh gốc trong catalog
NAME_FIXES = {
    "treasure_hoarders_insignia": "Treasure Hoarder Insignia",
    "operatives_constables_pocket_watch": "Operative's Constancy",
    "tainted_water": "Drop of Tainted Water",
    "quenpa_berry": "Quenepa Berry",
    "echoes_of_an_ancient_chord": "Echo of Scorching Might",
    "delirious_decadence_of_the_sacred_artisan": "Delirious Decadence of the Sacred Lord",
    "desolate_ward_of_the_sacred_artisan": "Delirious Desolation of the Sacred Lord",
    "will_of_the_sacred_artisan": "Delirious Demeanor of the Sacred Lord",
    "night_wind_mystic_tribulation": "Night-Wind's Mystic Consideration",
    "night_wind_mystic_omen": "Night-Wind's Mystic Premonition",
    "blazing_sacrificial_hearts_hesitation": "Blazing Sacrificial Heart's Hesitance",
}

HEADERS = {"User-Agent": "Genshin-bot-asset-sync/1.0"}
_thread_local = threading.local()


def get_session() -> requests.Session:
    if not hasattr(_thread_local, "session"):
        s = requests.Session()
        s.headers.update(HEADERS)
        _thread_local.session = s
    return _thread_local.session


def norm(text: str) -> str:
    return re.sub(r"[^a-z0-9]+", " ", (text or "").lower()).strip()


def load_image_map() -> dict[str, str]:
    with IMAGES_INDEX.open("r", encoding="utf-8") as f:
        data = json.load(f)
    mapping = {}
    for info in data.get("materials", {}).values():
        name = info.get("name", "")
        icon = info.get("icon", "")
        if name and icon:
            mapping[norm(name)] = icon
    return mapping


def download_file(url: str, dest: Path) -> bool:
    if dest.exists() and dest.stat().st_size > 0:
        return True
    try:
        r = get_session().get(url, timeout=15)
        r.raise_for_status()
        dest.write_bytes(r.content)
        return True
    except requests.RequestException as e:
        print(f"\n  [LỖI TẢI] {dest.name}: {e}")
        return False


def process_catalog(cfg: dict, img_map: dict[str, str]):
    catalog_path: Path = cfg["catalog"]
    out_dir: Path = cfg["out_dir"]
    rel_prefix: str = cfg["rel_prefix"]

    if not catalog_path.exists():
        print(f"Bỏ qua (không thấy file): {catalog_path.name}")
        return

    with catalog_path.open("r", encoding="utf-8") as f:
        data = json.load(f)

    items = data.get("items", []) if isinstance(data, dict) else data
    out_dir.mkdir(parents=True, exist_ok=True)

    tasks = []
    missing = []

    for item in items:
        item_id = item.get("id", "")
        if item_id in NAME_FIXES:
            item["name_en"] = NAME_FIXES[item_id]

        name_en = item.get("name_en", "")
        url = img_map.get(norm(name_en)) or img_map.get(norm(item_id))
        if not url:
            missing.append(f"{item_id} ({name_en})")
            continue
        item["icon_url"] = url
        dest = out_dir / f"{item_id}.png"
        tasks.append((item, url, dest))

    print(f"\n=== {catalog_path.name} ({len(tasks)}/{len(items)} mục khớp link) ===")
    downloaded = 0
    total = len(tasks)

    with ThreadPoolExecutor(max_workers=MAX_WORKERS) as ex:
        future_map = {ex.submit(download_file, url, dest): (item, dest) for item, url, dest in tasks}
        for idx, fut in enumerate(as_completed(future_map), 1):
            item, dest = future_map[fut]
            if fut.result():
                downloaded += 1
                item["icon_local"] = f"{rel_prefix}/{item['id']}.png"
            if idx % 20 == 0 or idx == total:
                print(f"  Tiến độ: {idx}/{total} (OK: {downloaded})", flush=True)

    with catalog_path.open("w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)

    print(f"Xong {catalog_path.name} | Tổng: {len(items)} | Đã có ảnh local: {downloaded} | Thiếu: {len(missing)}")
    if missing:
        print("Các mục chưa tìm thấy ảnh:")
        for m in missing:
            print("  -", m)


def main():
    img_map = load_image_map()
    print(f"Đã nạp {len(img_map)} ảnh từ {IMAGES_INDEX.name}")
    for cfg in TARGETS:
        process_catalog(cfg, img_map)


if __name__ == "__main__":
    main()