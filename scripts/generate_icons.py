import os
from PIL import Image, ImageDraw

SRC_PATH = "assets/icon_raw.png"
RES_DIR = "app/src/main/res"

SIZES = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
}

FOREGROUND_SIZES = {
    "mipmap-mdpi": 108,
    "mipmap-hdpi": 162,
    "mipmap-xhdpi": 216,
    "mipmap-xxhdpi": 324,
    "mipmap-xxxhdpi": 432,
}

def crop_center_icon(img: Image.Image) -> Image.Image:
    w, h = img.size
    side = int(min(w, h) * 0.85)
    left = (w - side) // 2
    top = (h - side) // 2
    return img.crop((left, top, left + side, top + side)).convert("RGBA")

def make_round(img: Image.Image) -> Image.Image:
    size = img.size[0]
    mask = Image.new("L", (size, size), 0)
    draw = ImageDraw.Draw(mask)
    draw.ellipse((0, 0, size, size), fill=255)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(img, (0, 0), mask)
    return out

def main():
    if os.path.exists(SRC_PATH):
        raw = Image.open(SRC_PATH)
        icon_square = crop_center_icon(raw)
    else:
        icon_square = Image.new("RGBA", (512, 512), (24, 34, 62, 255))
        draw = ImageDraw.Draw(icon_square)
        draw.ellipse((64, 64, 448, 448), fill=(56, 189, 248, 255))

    for folder, px in SIZES.items():
        out_dir = os.path.join(RES_DIR, folder)
        os.makedirs(out_dir, exist_ok=True)
        resized = icon_square.resize((px, px), Image.Resampling.LANCZOS)
        resized.save(os.path.join(out_dir, "ic_launcher.png"), "PNG")
        make_round(resized).save(os.path.join(out_dir, "ic_launcher_round.png"), "PNG")

    for folder, px in FOREGROUND_SIZES.items():
        out_dir = os.path.join(RES_DIR, folder)
        os.makedirs(out_dir, exist_ok=True)
        canvas = Image.new("RGBA", (px, px), (0, 0, 0, 0))
        inner_px = int(px * 0.72)
        resized_inner = icon_square.resize((inner_px, inner_px), Image.Resampling.LANCZOS)
        offset = (px - inner_px) // 2
        canvas.paste(resized_inner, (offset, offset), resized_inner)
        canvas.save(os.path.join(out_dir, "ic_launcher_foreground.png"), "PNG")

    print("Generate icons done!")

if __name__ == "__main__":
    main()
