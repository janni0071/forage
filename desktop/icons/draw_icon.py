"""Draws Forage's app icon: a leaf with a play button cut out of it (foraging, for videos), dark
plum on a pastel pink-to-lavender rounded square.

    python3 draw_icon.py ICON.png [ANDROID_FOREGROUND.xml]

The same outline becomes the Android launcher icon's foreground, as a vector within the adaptive
icon's safe zone (its background is the gradient, in ic_launcher_background.xml).
"""
import math
import sys
from PIL import Image, ImageDraw, ImageFilter

S = 1024
PINK, LAV = (247, 182, 207), (205, 184, 245)
INK = (62, 4, 35)
ANGLE = math.radians(40)  # the leaf points up and to the right
CENTER = (512, 512)


def rotate(points, cx, cy, angle):
    ca, sa = math.cos(angle), math.sin(angle)
    return [(cx + x * ca - y * sa, cy - (x * sa + y * ca)) for x, y in points]


def leaf(length=740, width=450, n=120):
    """The leaf's outline (clockwise on screen): two arcs that meet in a point at the tip and at the
    base, the tip side a little fuller."""
    upper, lower = [], []
    for i in range(n + 1):
        t = i / n
        x = (t - 0.5) * length
        # Fuller towards the tip than the base.
        half = math.sin(math.pi * t) ** 0.8 * (0.92 + 0.16 * t) * width / 2
        upper.append((x, half))
        lower.append((x, -half))
    return rotate(lower + upper[::-1], *CENTER, ANGLE)


def stem(length=120, width=34, n=24):
    """A short stem curving away from the leaf's base, turning the same way as the leaf (so where they
    overlap it stays filled)."""
    base = -0.5 * 740 + 6  # just inside the base, so they join
    left, right = [], []
    for i in range(n + 1):
        t = i / n
        x = base - t * length
        y = -0.18 * length * t * t  # curls slightly downwards
        left.append((x, y + width / 2))
        right.append((x, y - width / 2))
    return rotate(left + right[::-1], *CENTER, ANGLE)


def play(r=142, rounding=0.2, n=10):
    """A play button with rounded corners, turning the other way from the leaf (so it's a hole),
    shifted a little right of the leaf's middle, where a play button looks centred."""
    cx, cy = CENTER[0] + 22, CENTER[1] - 4
    corners = [(cx - r * 0.5, cy - r * 0.866), (cx + r, cy), (cx - r * 0.5, cy + r * 0.866)]
    out = []
    for i in range(3):
        p0, p1, p2 = corners[i - 1], corners[i], corners[(i + 1) % 3]
        a = (p1[0] + (p0[0] - p1[0]) * rounding, p1[1] + (p0[1] - p1[1]) * rounding)
        b = (p1[0] + (p2[0] - p1[0]) * rounding, p1[1] + (p2[1] - p1[1]) * rounding)
        for k in range(n + 1):
            t = k / n
            out.append(((1 - t) ** 2 * a[0] + 2 * (1 - t) * t * p1[0] + t * t * b[0],
                        (1 - t) ** 2 * a[1] + 2 * (1 - t) * t * p1[1] + t * t * b[1]))
    return out


def symbol_mask(scale=1):
    m = Image.new("L", (S * scale, S * scale), 0)
    d = ImageDraw.Draw(m)
    sc = lambda pts: [(x * scale, y * scale) for x, y in pts]
    d.polygon(sc(leaf()), fill=255)
    d.polygon(sc(stem()), fill=255)
    d.polygon(sc(play()), fill=0)
    # Drawn large and scaled down, for smooth edges.
    return m.resize((S, S), Image.LANCZOS) if scale > 1 else m


def draw_png(path):
    grad = Image.new("RGB", (S, S))
    px = grad.load()
    for y in range(S):
        for x in range(S):
            t = (x + y) / (2 * (S - 1))
            px[x, y] = tuple(round(a + (b - a) * t) for a, b in zip(PINK, LAV))
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle((40, 40, S - 40, S - 40), radius=230, fill=255)
    icon = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    icon.paste(grad, (0, 0), mask)
    shape = symbol_mask(scale=4)
    # A soft shadow below it, for depth.
    shadow = Image.new("RGBA", (S, S), INK + (0,))
    shadow.putalpha(shape.filter(ImageFilter.GaussianBlur(16)).point(lambda v: int(v * 0.28)))
    moved = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    moved.paste(shadow, (0, 12))
    icon = Image.alpha_composite(icon, moved)
    ink = Image.new("RGBA", (S, S), INK + (255,))
    ink.putalpha(shape)
    Image.alpha_composite(icon, ink).save(path)


def draw_vector(path):
    """The outline for Android's 108 dp adaptive icon: centred, its diagonal within the 66 dp safe circle."""
    parts = [leaf(), stem(), play()]
    xs = [x for p in parts for x, _ in p]
    ys = [y for p in parts for _, y in p]
    cx, cy = (min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2
    scale = 44 / max(max(xs) - min(xs), max(ys) - min(ys))
    def sub(points):
        coords = [f"{54 + (x - cx) * scale:.2f},{54 + (y - cy) * scale:.2f}" for x, y in points]
        return "M" + " L".join(coords) + " Z"
    data = " ".join(sub(p) for p in parts)
    with open(path, "w") as f:
        f.write(
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<!-- Forage's leaf with a play button cut out (drawn by desktop/icons/draw_icon.py), within the\n"
            "     adaptive icon's safe zone. The play button runs the other way round, so it's a hole. -->\n"
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">\n'
            f'    <path android:fillColor="#{INK[0]:02X}{INK[1]:02X}{INK[2]:02X}" android:fillType="nonZero"\n'
            f'        android:pathData="{data}" />\n'
            "</vector>\n"
        )


if __name__ == "__main__":
    draw_png(sys.argv[1])
    if len(sys.argv) > 2:
        draw_vector(sys.argv[2])
