"""Builds the black, white and sesame Shiba Inu sprites from the red one (the CC0 pack's Dog-2-Akita set).

The red set already has the Shiba layout: coat on the back and head, a darker shade on flanks and legs, and
"urajiro" (white cheeks, chest, belly and tail underside). Each colour keeps that layout:
  Black   black and tan: tan brow dots, muzzle, cheek edge and legs; the white stays.
  White   cream, with a slightly warmer top line and ears so the outline survives on light wallpapers.
  Sesame  red with black-tipped hair: darkest along the top of the back and head, fading into red below.
Placement is relative to the eye, the ground and the top edge of the coat in every frame, so markings move
with the dog.
Usage: python tools/pets/make_shiba_colours.py <directory with Akita-*.png> <pets/dogs directory>
Writes Dog-2-Akita-Black, -White and -Sesame there, with files named Shiba-<Colour>-<state>.png.
"""
import glob, os, sys
from PIL import Image

FRAME = 100
COAT, SHADE, WHITE, WHITE_SHADE = (206, 146, 84), (152, 104, 56), (230, 221, 195), (176, 168, 142)
DARK = (24, 15, 6)                                   # eyes and nose
# Hair flecks of the sesame coat: irregular on purpose, an even pattern looks like stitching.
FLECKS = (1, 1, 0, 1, 0, 0, 1, 1, 1, 0, 1, 0, 0)


class Frame:
    def __init__(self, image):
        self.image, self.px = image, image.load()
        self.left, self.top, self.right, self.bottom = image.getbbox()
        dark = sorted((x, y) for y in range(self.top, self.bottom) for x in range(self.left, self.right)
                      if self.colour(x, y) == DARK)
        # With closed eyes only the nose is left, three pixels in front of the eye.
        self.eye = (dark[0] if len(dark) > 1 else (dark[0][0] - 3, dark[0][1])) if dark else None
        self.eyes_open = len(dark) > 1

    def colour(self, x, y):
        if not (0 <= x < FRAME and 0 <= y < FRAME):
            return None
        r, g, b, a = self.px[x, y]
        return (r, g, b) if a > 40 else None

    def in_head(self, x, y):
        return bool(self.eye) and self.eye[0] - 5 <= x <= self.eye[0] + 4 and self.eye[1] - 4 <= y <= self.eye[1] + 2

    def in_ear(self, x, y):
        return bool(self.eye) and abs(x - self.eye[0]) <= 4 and y < self.eye[1] - 1

    def on_leg(self, x, y):
        """Part of a narrow run of pixels near the ground; a lifted leg makes the run a little wider."""
        height = self.bottom - y
        if height > 7:
            return False
        if self.colour(x - 1, y) == WHITE_SHADE and self.colour(x, y + 1):
            return True                              # front leg, seen past the white inside of the other one
        a = b = x
        while self.colour(a - 1, y):
            a -= 1
        while self.colour(b + 1, y):
            b += 1
        return b - a + 1 <= (8 if height <= 5 else 5)

    def coat_depth(self, x, y):
        """How many coat pixels lie directly above this one."""
        depth = 0
        while self.colour(x, y - 1 - depth) == COAT:
            depth += 1
        return depth


def black(f, x, y, c):
    tan, deep_tan, coat, coat_shade = (196, 128, 70), (160, 100, 54), (50, 47, 51), (34, 32, 36)
    if f.eye:
        ex, ey = f.eye
        if c == COAT and (x, y) == (ex, ey - 1):
            return (224, 160, 96)                    # brow dot: the "four-eyed" look
        if c == COAT and y == ey and ex < x <= ex + 2 and f.eyes_open:
            return tan if x == ex + 2 else deep_tan  # muzzle, so eye and nose stay visible
    if c == COAT:
        return coat
    if c == SHADE:
        return deep_tan if f.on_leg(x, y) else (84, 74, 78) if f.in_ear(x, y) else coat_shade
    if c == WHITE and f.in_head(x, y) and f.colour(x - 1, y) == COAT:
        return tan                                   # tan edge between the black head and the white cheek
    return c


def white(f, x, y, c):
    if c == COAT:
        return (240, 226, 200) if f.coat_depth(x, y) == 0 else (248, 242, 229)
    if c == SHADE:
        return (226, 188, 160) if f.in_ear(x, y) else (221, 206, 182)
    return {WHITE: (255, 253, 247), WHITE_SHADE: (226, 217, 200)}.get(c, c)


def sesame(f, x, y, c):
    tip, dark, mixed, red = (68, 55, 50), (100, 74, 58), (146, 98, 64), (184, 122, 74)
    if c == COAT:
        depth = f.coat_depth(x, y) + 1 - FLECKS[(x - (f.eye[0] if f.eye else f.left)) % len(FLECKS)]
        return (tip, dark, mixed, red)[min(depth, 3)]
    if c == SHADE:
        return (92, 68, 56) if f.in_ear(x, y) else (138, 88, 52)
    return c


COLOURS = {'Black': black, 'White': white, 'Sesame': sesame}


def main(source, target):
    for name, paint in COLOURS.items():
        folder = os.path.join(target, f'Dog-2-Akita-{name}')
        os.makedirs(folder, exist_ok=True)
        for path in sorted(glob.glob(os.path.join(source, 'Akita-*.png'))):
            sheet = Image.open(path).convert('RGBA')
            result = sheet.copy()
            for x0 in range(0, sheet.size[0], FRAME):
                frame = Frame(sheet.crop((x0, 0, x0 + FRAME, FRAME)))
                for y in range(frame.top, frame.bottom):
                    for x in range(frame.left, frame.right):
                        c = frame.colour(x, y)
                        if c:
                            result.putpixel((x0 + x, y), paint(frame, x, y, c) + (sheet.getpixel((x0 + x, y))[3],))
            result.save(os.path.join(folder, f'Shiba-{name}-' + os.path.basename(path)[len('Akita-'):]))


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2])
