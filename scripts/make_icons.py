#!/usr/bin/env python3
"""
Generate launcher icons from the user-supplied camera image.
- Crop away the top watermark strip.
- Crop to a centered square containing the camera + yellow circle.
- Fill transparent/white corners with the dominant yellow background color.
- Export legacy PNGs for all densities (mdpi..xxxhdpi).
"""
from pathlib import Path
from PIL import Image
import numpy as np

BASE = Path(__file__).resolve().parent.parent / "app" / "src" / "main" / "res"
SRC = Path(r"C:\Users\jason\.workbuddy\clipboard-images\clipboard-2026-08-12T14-53-43-487Z-f85032d1.png")

# Legacy launcher icon sizes (square)
SIZES = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
}


def dominant_yellow_color(arr):
    """Estimate the yellow circle background color from non-white/opaque pixels."""
    # arr shape (H,W,4)
    mask = arr[:, :, 3] > 30
    # exclude near-white
    white_mask = (arr[:, :, 0] > 240) & (arr[:, :, 1] > 240) & (arr[:, :, 2] > 240)
    # yellow-ish: red and green high, blue lower
    yellowish = (
        mask & ~white_mask
        & (arr[:, :, 0] > 150) & (arr[:, :, 1] > 140)
        & (arr[:, :, 0] + arr[:, :, 1] > 2 * arr[:, :, 2] + 40)
    )
    if np.count_nonzero(yellowish) < 100:
        # fallback: average of all non-white opaque pixels
        fallback = mask & ~white_mask
        if np.count_nonzero(fallback) < 100:
            return np.array([255, 215, 80, 255], dtype=np.uint8)
        return np.mean(arr[fallback], axis=0).astype(np.uint8)
    return np.mean(arr[yellowish], axis=0).astype(np.uint8)


def make_icon():
    if not SRC.exists():
        print(f"Source image not found: {SRC}")
        return

    im = Image.open(SRC).convert("RGBA")
    w, h = im.size
    print(f"Source size: {w}x{h}")

    # Crop away top watermark strip (~150px on a 1024-wide image)
    top_crop = int(h * 0.15)
    cropped = im.crop((0, top_crop, w, h))
    cw, ch = cropped.size

    # Center-crop to the largest square
    side = min(cw, ch)
    left = (cw - side) // 2
    top = (ch - side) // 2
    square = cropped.crop((left, top, left + side, top + side))
    arr = np.array(square)

    # Fill transparent / white corners with the dominant yellow
    bg = dominant_yellow_color(arr)
    print(f"Background fill color: {bg.tolist()}")

    h2, w2 = arr.shape[:2]
    for y in range(h2):
        for x in range(w2):
            r, g, b, a = arr[y, x]
            if a < 30 or (r > 240 and g > 240 and b > 240):
                arr[y, x] = bg

    final = Image.fromarray(arr)

    # 将中心内容相对中心放大 1.2 倍（用户要求：图标中心放大），再裁剪回原尺寸
    CENTER_ZOOM = 1.2
    fw, fh = final.size
    big = final.resize((int(fw * CENTER_ZOOM), int(fh * CENTER_ZOOM)), Image.LANCZOS)
    left = (big.width - fw) // 2
    top = (big.height - fh) // 2
    final = big.crop((left, top, left + fw, top + fh))

    # Save legacy PNGs for all densities
    for folder, size in SIZES.items():
        out_dir = BASE / folder
        out_dir.mkdir(parents=True, exist_ok=True)
        out_path = out_dir / "ic_launcher.png"
        resized = final.resize((size, size), Image.LANCZOS)
        resized.save(out_path, "PNG")
        print(f"Wrote {out_path} ({size}x{size})")

    print("Done.")


if __name__ == "__main__":
    make_icon()
