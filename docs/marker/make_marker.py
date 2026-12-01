"""Builds the BSG XR robot marker: a high-contrast, non-repeating, corner-rich image that ARCore's
Augmented Images can track, with an arrow showing which way the robot's front is."""
import random, sys
from PIL import Image, ImageDraw, ImageFont

S = 1024
rnd = random.Random(20261201)
img = Image.new("L", (S, S), 255)
d = ImageDraw.Draw(img)
# Thick black frame with a notch so the image has no rotational symmetry.
d.rectangle([0, 0, S - 1, S - 1], outline=0, width=40)
d.rectangle([S - 220, S - 60, S - 60, S - 20], fill=255)
inner = (70, 230, S - 70, S - 70)
# Many distinct shapes of different sizes, greys and orientations: lots of unique corners.
for i in range(170):
    x = rnd.randint(inner[0], inner[2]); y = rnd.randint(inner[1], inner[3])
    r = rnd.choice([8, 12, 18, 26, 38, 52])
    shade = rnd.choice([0, 0, 0, 40, 90])
    kind = rnd.random()
    if kind < 0.35:
        n = rnd.randint(3, 6)
        pts = []
        for k in range(n):
            a = rnd.random() * 6.283
            rr = r * (0.5 + rnd.random())
            pts.append((x + rr * __import__("math").cos(a), y + rr * __import__("math").sin(a)))
        d.polygon(pts, fill=shade)
    elif kind < 0.6:
        d.rectangle([x - r, y - r // 2, x + r, y + r // 2], fill=shade)
    elif kind < 0.8:
        d.ellipse([x - r // 2, y - r // 2, x + r // 2, y + r // 2], outline=shade, width=max(3, r // 5))
    else:
        d.line([x - r, y - r, x + r, y + r // 3], fill=shade, width=max(4, r // 4))
# Front arrow and title in a clear band at the top.
d.rectangle([60, 55, S - 60, 205], fill=255)
cx = S // 2
d.polygon([(cx, 60), (cx - 80, 150), (cx - 30, 150), (cx - 30, 200), (cx + 30, 200), (cx + 30, 150), (cx + 80, 150)], fill=0)
try:
    font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 54)
    small = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 34)
except OSError:
    font = small = ImageFont.load_default()
d.text((90, 95), "BSG XR", font=font, fill=0)
d.text((S - 330, 110), "FRONT", font=small, fill=0)
img.save(sys.argv[1])
