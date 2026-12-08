#!/usr/bin/env python3
"""
Apply custom branding from branding.json to HushFeed source files before building.
Designed to be idempotent and safe to run after every upstream git merge from
SysAdminDoc/hushfeed without causing merge conflicts.
"""

import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BRANDING_FILE = ROOT / "branding.json"


def replace_in_file(path: Path, replacements: list[tuple[str, str, int]]) -> bool:
    if not path.exists():
        print(f"[branding] Skipped (not found): {path.relative_to(ROOT)}")
        return False
    original = path.read_text(encoding="utf-8")
    updated = original
    for pattern, repl, count in replacements:
        updated = re.sub(pattern, repl, updated, count=count)
    if updated != original:
        path.write_text(updated, encoding="utf-8")
        print(f"[branding] Updated: {path.relative_to(ROOT)}")
        return True
    print(f"[branding] Already up to date: {path.relative_to(ROOT)}")
    return False


def main() -> None:
    cfg = json.loads(BRANDING_FILE.read_text(encoding="utf-8"))
    brand = cfg.get("brand_name", "Z-Feed").strip() or "Z-Feed"
    badge = cfg.get("short_badge", brand[:1].upper()).strip() or "Z"
    desc = cfg.get("description", f"{brand} Morphe patches for TikTok & TikTok Lite.").strip()

    safe_brand = brand.replace("\\", "\\\\").replace('"', '\\"')
    safe_badge = badge.replace("\\", "\\\\").replace('"', '\\"')
    safe_desc = desc.replace("\\", "\\\\").replace('"', '\\"')

    # 1. Morphe bundle metadata in patches/build.gradle.kts (only the first match inside about { ... })
    replace_in_file(
        ROOT / "patches/build.gradle.kts",
        [
            (r'(?m)^(\s*)name\s*=\s*"[^"]*"', rf'\1name = "{safe_brand}"', 1),
            (r'(?m)^(\s*)description\s*=\s*"[^"]*"', rf'\1description = "{safe_desc}"', 1),
        ],
    )

    # 2. TikTok Lite profile menu row title
    replace_in_file(
        ROOT / "patches/src/main/kotlin/app/morphe/patches/tiktok/misc/settings/LiteSettingsHost.kt",
        [
            (r'internal const val HUSHFEED_ROW_TITLE\s*=\s*"[^"]*"', f'internal const val HUSHFEED_ROW_TITLE = "{safe_brand}"', 1),
        ],
    )

    # 3. Settings screen main header title
    replace_in_file(
        ROOT / "extensions/tiktok/src/main/java/app/morphe/extension/tiktok/settings/preference/SettingsHeader.java",
        [
            (r'private static final String NAME_TEXT\s*=\s*"[^"]*";', f'private static final String NAME_TEXT = "{safe_brand}";', 1),
        ],
    )

    # 4. App icon long-press shortcut label
    replace_in_file(
        ROOT / "extensions/tiktok/src/main/java/app/morphe/extension/tiktok/settings/LauncherSettingsShortcut.java",
        [
            (r'\.setShortLabel\("[^"]*"\)', f'.setShortLabel("{safe_brand}")', 1),
            (r'L10n\.t\(context,\s*"Open Hushfeed settings"\)', f'"Open {safe_brand} settings"', 1),
        ],
    )

    # 5. Z-Feed floating shortcut badge & title
    replace_in_file(
        ROOT / "extensions/tiktok/src/main/java/app/morphe/extension/tiktok/zfeed/LiteFloatingShortcut.java",
        [
            (r'private static final String BRAND_NAME\s*=\s*"[^"]*";', f'private static final String BRAND_NAME = "{safe_brand}";', 1),
            (r'private static final String BADGE_TEXT\s*=\s*"[^"]*";', f'private static final String BADGE_TEXT = "{safe_badge}";', 1),
        ],
    )

    print(f"[branding] Applied brand '{brand}' (badge '{badge}') successfully.")


if __name__ == "__main__":
    main()
