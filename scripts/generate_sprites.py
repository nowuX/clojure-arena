"""
Generates dark, gothic/eerie Smash-style pixel-art spritesheets and stage textures
for Clojure Arena (64x64 frames from a 32x32 pixel grid scaled 2x).

Produces:
- public/assets/sprites/fighter_<color>.png  (10 frames x 64x64 = 640x64 RGBA)
  Frames:
    0: idle_0    1: idle_1    2: run_0     3: run_1
    4: run_2     5: jump      6: fall      7: attack
    8: dash      9: ledge
- public/assets/platform-main.png  (460x24 RGBA dark obsidian monolith slab)
- public/assets/platform-semi.png  (120x14 RGBA spectral rune bridge)
- public/assets/grenade.png        (24x24 RGBA cursed void-core orb)
"""

import os
from PIL import Image, ImageDraw

OUT_DIR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "public", "assets")
SPRITES_DIR = f"{OUT_DIR}/sprites"

# Deep obsidian/iron bodies with intense glowing spectral accents
FIGHTER_THEMES = {
    "cyan": {
        "outline": (4, 5, 10, 255),
        "armor_d": (14, 18, 28, 255),
        "armor_m": (26, 34, 50, 255),
        "armor_l": (58, 74, 102, 255),
        "cloak_d": (10, 18, 28, 255),
        "cloak_m": (17, 48, 66, 255),
        "glow_d": (8, 145, 178, 255),
        "glow_m": (34, 211, 238, 255),
        "glow_h": (207, 250, 254, 255),
        "style": "wraith",
    },
    "crimson": {
        "outline": (6, 4, 8, 255),
        "armor_d": (20, 12, 18, 255),
        "armor_m": (40, 22, 30, 255),
        "armor_l": (88, 52, 64, 255),
        "cloak_d": (36, 8, 18, 255),
        "cloak_m": (88, 14, 34, 255),
        "glow_d": (159, 18, 57, 255),
        "glow_m": (225, 29, 72, 255),
        "glow_h": (254, 205, 211, 255),
        "style": "dreadknight",
    },
    "amber": {
        "outline": (7, 5, 4, 255),
        "armor_d": (22, 17, 14, 255),
        "armor_m": (46, 36, 28, 255),
        "armor_l": (96, 76, 56, 255),
        "cloak_d": (36, 18, 8, 255),
        "cloak_m": (92, 42, 10, 255),
        "glow_d": (180, 83, 9, 255),
        "glow_m": (245, 158, 11, 255),
        "glow_h": (254, 243, 199, 255),
        "style": "executioner",
    },
    "green": {
        "outline": (4, 7, 6, 255),
        "armor_d": (12, 20, 16, 255),
        "armor_m": (24, 40, 32, 255),
        "armor_l": (56, 86, 70, 255),
        "cloak_d": (10, 28, 18, 255),
        "cloak_m": (18, 64, 38, 255),
        "glow_d": (22, 163, 74, 255),
        "glow_m": (74, 222, 128, 255),
        "glow_h": (220, 252, 231, 255),
        "style": "reaper",
    },
}


def rect(im, x0, y0, w, h, color):
    for y in range(y0, y0 + h):
        for x in range(x0, x0 + w):
            if 0 <= x < im.width and 0 <= y < im.height:
                im.putpixel((x, y), color)


def put(im, x, y, color):
    if 0 <= x < im.width and 0 <= y < im.height:
        im.putpixel((x, y), color)


def add_outline(im, outline_color):
    w, h = im.size
    src = im.copy()
    for y in range(h):
        for x in range(w):
            if src.getpixel((x, y))[3] == 0:
                for dx, dy in [(-1, 0), (1, 0), (0, -1), (0, 1)]:
                    nx, ny = x + dx, y + dy
                    if 0 <= nx < w and 0 <= ny < h and src.getpixel((nx, ny))[3] > 0:
                        im.putpixel((x, y), outline_color)
                        break


def build_fighter_frame(theme: dict, state: str) -> Image.Image:
    """Draw a dark gothic 32x32 pixel-art fighter facing RIGHT, scaled 2x to 64x64."""
    im = Image.new("RGBA", (32, 32), (0, 0, 0, 0))
    ad = theme["armor_d"]
    am = theme["armor_m"]
    al = theme["armor_l"]
    cd = theme["cloak_d"]
    cm = theme["cloak_m"]
    gd = theme["glow_d"]
    gm = theme["glow_m"]
    gh = theme["glow_h"]
    style = theme["style"]

    bob = 1 if state == "idle_1" else (-1 if state in ("jump", "run_1") else 0)
    lean = 1 if state in ("run_0", "run_1", "run_2", "attack") else (2 if state == "dash" else 0)

    hx = 11 + lean
    hy = 6 + bob
    bx = 11 + lean
    by = 15 + bob

    # --- Tattered Spectral Cloak / Mantle (behind body) ---
    lift = -2 if state in ("jump", "dash", "run_1") else (1 if state == "fall" else 0)
    rect(im, bx - 5, by + 1 + lift, 6, 9, cd)
    rect(im, bx - 7, by + 3 + lift, 3, 7, cm)
    # Tattered jagged hem
    put(im, bx - 8, by + 5 + lift, gm)
    put(im, bx - 7, by + 10 + lift, cd)
    put(im, bx - 5, by + 11 + lift, gm)
    put(im, bx - 3, by + 10 + lift, cd)
    if state == "dash":
        # Long billowing phantom trails
        rect(im, bx - 10, by + 2, 5, 2, gm)
        rect(im, bx - 11, by + 5, 4, 2, gd)

    # --- Dark Hood / Skull-Helm (9x9) ---
    rect(im, hx, hy, 9, 9, am)
    rect(im, hx + 1, hy, 7, 2, al)          # cold steel crown highlight
    rect(im, hx + 1, hy + 3, 7, 5, ad)      # pitch-dark face shadow hollow
    rect(im, hx + 2, hy + 7, 6, 2, al)      # iron jaw / collar guard

    if style == "wraith":
        # Flowing jagged phantom cowl + glowing soul scarf
        rect(im, hx - 2, hy + 1, 3, 6, cm)
        put(im, hx - 3, hy + 2, gm)
        rect(im, hx + 2, hy - 2, 4, 2, al)
        rect(im, hx - 4, by + 1 + lift, 5, 2, gm)
    elif style == "dreadknight":
        # Swept demonic twin horns
        rect(im, hx + 1, hy - 3, 2, 3, al)
        put(im, hx, hy - 4, gm)
        rect(im, hx + 6, hy - 2, 2, 2, al)
        put(im, hx + 7, hy - 3, gm)
    elif style == "executioner":
        # Tall pointed iron cage helm + ember crest
        rect(im, hx + 2, hy - 3, 5, 3, al)
        rect(im, hx + 3, hy - 4, 3, 1, gm)
        put(im, hx + 4, hy + 4, gm)         # glowing grate slit
    elif style == "reaper":
        # Deep pointed necromancer hood + twin bone crests
        rect(im, hx - 1, hy + 1, 2, 7, cd)
        rect(im, hx + 1, hy - 2, 6, 2, cm)
        put(im, hx - 1, hy - 1, gm)
        put(im, hx + 2, hy - 3, gh)

    # Piercing Glowing Eyes (menacing asymmetric slit)
    rect(im, hx + 5, hy + 4, 3, 2, gm)
    put(im, hx + 6, hy + 4, gh)
    put(im, hx + 7, hy + 4, gh)

    # --- Dark Armored Torso + Glowing Soul Rune ---
    rect(im, bx, by, 9, 8, ad)
    rect(im, bx + 1, by, 7, 6, am)
    rect(im, bx - 1, by, 3, 3, al)          # spiked back pauldron
    rect(im, bx + 7, by, 3, 3, al)          # front pauldron
    put(im, bx - 1, by - 1, gm)
    # Glowing chest core rune
    rect(im, bx + 4, by + 2, 2, 2, gd)
    put(im, bx + 5, by + 2, gh)
    rect(im, bx, by + 6, 9, 2, al)          # heavy iron belt

    # --- Armored Greaves / Legs (feet at y=29) ---
    ly = by + 8
    if state in ("idle_0", "idle_1"):
        rect(im, bx + 1, ly, 3, 5 - bob, ad)
        rect(im, bx + 5, ly, 3, 5 - bob, ad)
        rect(im, bx + 1, ly + 3 - bob, 4, 2, am)
        rect(im, bx + 5, ly + 3 - bob, 4, 2, al)
        put(im, bx + 8, ly + 4 - bob, gm)
    elif state == "run_0":
        rect(im, bx - 2, ly, 4, 4, ad)
        rect(im, bx + 6, ly - 1, 4, 4, al)
        put(im, bx + 9, ly + 1, gm)
    elif state == "run_1":
        rect(im, bx + 2, ly, 4, 5, am)
        rect(im, bx + 5, ly + 1, 3, 4, ad)
    elif state == "run_2":
        rect(im, bx + 6, ly, 4, 4, al)
        rect(im, bx - 2, ly + 1, 4, 4, ad)
        put(im, bx - 2, ly + 4, gm)
    elif state == "jump":
        rect(im, bx + 1, ly - 1, 3, 4, ad)
        rect(im, bx + 5, ly - 2, 4, 3, al)
        put(im, bx + 8, ly - 1, gm)
    elif state == "fall":
        rect(im, bx, ly, 3, 6, ad)
        rect(im, bx + 6, ly, 3, 6, am)
    elif state == "dash":
        rect(im, bx - 4, ly - 1, 5, 3, ad)
        rect(im, bx + 4, ly, 5, 3, al)
        put(im, bx + 8, ly + 1, gm)
    elif state == "attack":
        rect(im, bx - 1, ly, 4, 5, ad)
        rect(im, bx + 6, ly, 4, 5, al)
        put(im, bx + 9, ly + 3, gm)
    elif state == "ledge":
        rect(im, bx + 2, ly, 3, 6, ad)
        rect(im, bx + 5, ly + 1, 3, 6, am)

    # --- Weapons & Gauntlets ---
    if state == "attack":
        rect(im, bx + 7, by + 2, 4, 2, al)
        if style == "dreadknight":
            # Massive blood greatsword
            rect(im, bx + 10, by - 1, 2, 7, al)
            rect(im, bx + 12, by + 1, 8, 3, gd)
            rect(im, bx + 12, by + 2, 9, 1, gh)
            put(im, bx + 21, by + 2, gm)
        elif style == "executioner":
            # Heavy molten war-halberd
            rect(im, bx + 10, by + 2, 6, 1, al)
            rect(im, bx + 14, by - 3, 3, 8, gd)
            rect(im, bx + 16, by - 2, 2, 6, gm)
            put(im, bx + 17, by, gh)
        elif style == "reaper":
            # Twin curved venom fangs
            rect(im, bx + 10, by - 1, 7, 2, gm)
            rect(im, bx + 11, by + 3, 7, 2, gd)
            put(im, bx + 17, by - 1, gh)
            put(im, bx + 18, by + 3, gh)
        else:
            # Cursed spectral katana / scythe arc
            rect(im, bx + 10, by + 1, 9, 2, gm)
            rect(im, bx + 12, by, 7, 1, gh)
            put(im, bx + 19, by + 2, gh)
    elif state == "ledge":
        # Clawed gauntlet clutching the ledge corner
        rect(im, bx + 7, hy + 2, 3, 5, al)
        rect(im, bx + 8, hy, 3, 2, gm)
    elif state == "dash":
        rect(im, bx - 4, by + 2, 5, 2, al)
        put(im, bx - 5, by + 2, gm)
    elif state == "jump":
        rect(im, bx + 7, by - 2, 3, 4, al)
        put(im, bx + 8, by - 3, gm)
    else:
        # Guarding claw + sheathed/held dark weapon tip behind
        arm_y = by + 3 + (1 if state == "run_2" else 0)
        rect(im, bx + 6, arm_y, 4, 2, al)
        put(im, bx + 9, arm_y, gm)
        rect(im, bx - 3, by + 3, 3, 2, gd)

    add_outline(im, theme["outline"])
    return im.resize((64, 64), Image.Resampling.NEAREST)


def generate_fighter_sheets():
    states = [
        "idle_0", "idle_1", "run_0", "run_1", "run_2",
        "jump", "fall", "attack", "dash", "ledge",
    ]
    for name, theme in FIGHTER_THEMES.items():
        sheet = Image.new("RGBA", (64 * len(states), 64), (0, 0, 0, 0))
        for idx, state in enumerate(states):
            frame = build_fighter_frame(theme, state)
            sheet.paste(frame, (idx * 64, 0))
        path = f"{SPRITES_DIR}/fighter_{name}.png"
        sheet.save(path)
        print("Saved:", path)


def generate_platforms():
    # Gothic dark basalt/obsidian main stage slab (460 x 24)
    w, h = 460, 24
    main = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(main)
    d.rectangle([0, 0, w - 1, 17], fill=(15, 18, 28, 255), outline=(5, 6, 10, 255))
    # Cold moonlit stone deck
    d.rectangle([2, 1, w - 3, 5], fill=(46, 56, 76, 255))
    d.line([(2, 1), (w - 3, 1)], fill=(148, 163, 184, 255), width=1)
    d.line([(2, 2), (w - 3, 2)], fill=(84, 98, 124, 255), width=1)
    # Carved obsidian panels & eerie spectral runes
    for x in range(18, w - 28, 38):
        d.rectangle([x, 7, x + 26, 14], fill=(9, 11, 18, 255), outline=(36, 44, 62, 255))
        d.line([(x + 5, 10), (x + 21, 10)], fill=(56, 189, 248, 175), width=1)
        d.point([(x + 13, 8), (x + 13, 12)], fill=(224, 242, 254, 200))
    # Iron corner claws for ledge-grab affordance
    for cx in (0, w - 15):
        d.rectangle([cx, 0, cx + 14, 17], fill=(32, 38, 54, 255), outline=(5, 6, 10, 255))
        d.rectangle([cx + 2, 2, cx + 12, 5], fill=(186, 202, 224, 255))
        d.rectangle([cx + 5, 8, cx + 9, 13], fill=(56, 189, 248, 235))
    # Subtle abyssal underglow
    d.line([(16, 18), (w - 17, 18)], fill=(56, 189, 248, 105), width=2)
    d.line([(36, 21), (w - 37, 21)], fill=(30, 64, 175, 55), width=2)
    main.save(f"{OUT_DIR}/platform-main.png")

    # Dark spectral semisolid bridge (120 x 14)
    sw, sh = 120, 14
    semi = Image.new("RGBA", (sw, sh), (0, 0, 0, 0))
    sd = ImageDraw.Draw(semi)
    sd.rectangle([0, 0, sw - 1, 8], fill=(12, 16, 28, 220), outline=(88, 118, 158, 235))
    sd.line([(2, 1), (sw - 3, 1)], fill=(203, 213, 225, 255), width=2)
    sd.line([(6, 5), (sw - 7, 5)], fill=(56, 189, 248, 195), width=1)
    for ex in (0, sw - 6):
        sd.rectangle([ex, 0, ex + 5, 9], fill=(71, 85, 105, 255), outline=(5, 7, 12, 255))
    sd.line([(12, 10), (sw - 13, 10)], fill=(56, 189, 248, 80), width=2)
    semi.save(f"{OUT_DIR}/platform-semi.png")
    print("Saved dark gothic platforms")


def generate_grenade():
    # 24x24 cursed void-core grenade orb
    im = Image.new("RGBA", (24, 24), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    d.ellipse([1, 1, 22, 22], fill=(225, 29, 72, 55))
    d.ellipse([3, 3, 20, 20], fill=(56, 189, 248, 115))
    d.ellipse([5, 5, 18, 18], fill=(14, 18, 28, 255), outline=(203, 213, 225, 255))
    d.ellipse([8, 8, 15, 15], fill=(248, 250, 252, 255))
    d.ellipse([9, 9, 13, 13], fill=(56, 189, 248, 255))
    d.line([(5, 12), (18, 12)], fill=(226, 232, 240, 220), width=1)
    d.line([(12, 5), (12, 18)], fill=(226, 232, 240, 220), width=1)
    im.save(f"{OUT_DIR}/grenade.png")
    print("Saved grenade texture")


if __name__ == "__main__":
    os.makedirs(SPRITES_DIR, exist_ok=True)
    generate_fighter_sheets()
    generate_platforms()
    generate_grenade()
