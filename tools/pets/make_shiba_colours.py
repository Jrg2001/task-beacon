"""Build all four Shiba coats from the original CC0 Akita sheets in tools/pets/akita.

Run python tools/pets/make_shiba_colours.py to refresh the bundled packs, or pass
an Akita input directory and a dogs output directory to generate elsewhere.
Keep the red pack's original names so existing pet selections still work.
"""
import sys
from pathlib import Path

from PIL import Image

SOURCE = Path(__file__).resolve().parent / 'akita'
DOGS = SOURCE.parents[2] / 'ui-desktop/src/main/resources/pets/dogs'
FRAME = 100
COAT, SHADE, WHITE, WHITE_SHADE = (206, 146, 84), (152, 104, 56), (230, 221, 195), (176, 168, 142)
DARK = (24, 15, 6)  # eyes and nose


class Frame:
    def __init__(self, image, pose):
        self.left, top, right, self.bottom = image.getbbox()
        px = image.load()
        self.pixels = {(x, y): px[x, y][:3]
                       for y in range(top, self.bottom) for x in range(self.left, right)
                       if px[x, y][3] > 40}
        dark = sorted(point for point, colour in self.pixels.items() if colour == DARK)
        self.eyes_open = len(dark) > 1
        # During sleep only the nose is visible, three pixels ahead of the eye.
        self.ex, self.ey = dark[0] if self.eyes_open else (dark[0][0] - 3, dark[0][1])
        self.seated = pose in ('sitting', 'licking2', 'itching')
        self.resting = self.bottom - top <= 10
        # Follow the belly as the hind legs lift off the ground. Exclude the white
        # tail and muzzle. The scratching pose has only a seated foreleg visible.
        self.belly = min((y for (x, y), c in self.pixels.items()
                          if c == WHITE and self.left + 5 <= x < self.ex - 3),
                         default=self.bottom - 5)
        self.shape_head()

    def shape_head(self):
        x, y = self.ex, self.ey
        # Broaden the ear bases, leaving two distinct tips and a small warm inner ear.
        self.pixels[x - 3, y - 2] = COAT
        self.pixels[x - 2, y - 2] = SHADE
        self.pixels[x - 1, y - 2] = COAT
        self.pixels[x, y - 2] = COAT
        self.pixels[x + 1, y - 3] = COAT
        self.pixels[x - 4, y - 1] = COAT
        # Widen the pale cheek and taper it into the chest. Preserve the open
        # jaw, tongue and the ground line of a resting dog.
        for dx, dy in ((-3, 1), (-3, 2), (-3, 3), (-2, 4), (-1, 4)):
            point = x + dx, y + dy
            if self.pixels.get(point) in (COAT, SHADE, WHITE_SHADE):
                self.pixels[point] = WHITE

    def in_ear(self, x, y):
        return self.ex - 3 <= x <= self.ex + 1 and y < self.ey - 1

    def on_leg(self, x, y):
        if self.resting:
            return y == self.bottom - 1 and self.ex - 6 <= x < self.ex - 2
        if self.seated:
            return x >= self.ex - 4 and y >= self.belly
        return y >= self.belly

    def coat_depth(self, x, y):
        depth = 0
        while self.pixels.get((x, y - 1 - depth)) == COAT:
            depth += 1
        return depth


RED = {COAT: (217, 137, 67), SHADE: (165, 91, 43), WHITE: (255, 239, 207), WHITE_SHADE: (206, 176, 137)}


def red(f, x, y, c):
    if c == SHADE and f.in_ear(x, y):
        return (143, 79, 49)
    return RED.get(c, c)


def black(f, x, y, c):
    tan, deep_tan = (194, 119, 60), (143, 81, 45)
    dx, dy = x - f.ex, y - f.ey
    if c == COAT:
        if dy == -1 and dx in (-1, 0):
            return (235, 170, 99) if dx == 0 else tan
        if dy == 0 and dx in (1, 2) and f.eyes_open:
            return tan if dx == 2 else deep_tan
        return (57, 49, 46)
    if c == SHADE:
        if f.in_ear(x, y):
            return (104, 77, 65)
        if f.on_leg(x, y):
            return deep_tan if y == f.belly else tan
        return (36, 31, 30)
    if c == WHITE and -4 <= dx < 0 and 0 <= dy <= 2 and f.pixels.get((x - 1, y)) == COAT:
        return tan
    return RED.get(c, c)


def white(f, x, y, c):
    if c == COAT:
        return (222, 198, 162) if f.coat_depth(x, y) == 0 else (249, 241, 225)
    if c == SHADE:
        return (223, 164, 138) if f.in_ear(x, y) else (199, 179, 153)
    if c == WHITE:
        return (228, 209, 179) if (x, y - 1) not in f.pixels else (255, 253, 247)
    return (223, 211, 192) if c == WHITE_SHADE else c


# Black-tipped hairs over a red base, dense enough that the dog still reads as sesame
# (not a spotted red one) at its real size. One row per pixel below the top line; the
# columns count from the eye, which moves with the body while the tail wags.
SESAME = (
    'dddmdddmddddmd',
    'mdmmdmrmmdmmrm',
    'rmrrmrrrmrrmrr',
)
TIPS = {'d': (74, 56, 49), 'm': (128, 84, 58), 'r': (190, 117, 64)}


def sesame(f, x, y, c):
    if c == COAT:
        dx, dy = x - f.ex, y - f.ey
        if dx >= -4 and dy <= 1:
            if dy < -1 or (dy == -1 and dx in (-3, 0)):
                return TIPS['d']
            return TIPS['m'] if dy == -1 or dx == -4 else TIPS['r']
        depth = f.coat_depth(x, y)
        if depth < len(SESAME):
            row = SESAME[depth]
            return TIPS[row[(x - f.ex) % len(row)]]
        return TIPS['r']
    if c == SHADE:
        return (105, 70, 54) if f.in_ear(x, y) else (138, 82, 46)
    return RED.get(c, c)


COLOURS = {'Red': red, 'Black': black, 'White': white, 'Sesame': sesame}


def main(source=SOURCE, target=DOGS):
    source, target = Path(source), Path(target)
    # Older commands pass the bundled red directory, now itself a generated pack.
    if source.resolve() == DOGS / 'Dog-2-Akita':
        source = SOURCE
    if source.resolve() == (target / 'Dog-2-Akita').resolve():
        raise ValueError('Choose an output directory separate from the original Akita sheets')
    paths = sorted(source.glob('Akita-*.png'))
    if not paths:
        raise FileNotFoundError(f'No Akita sheets in {source}')
    for path in paths:
        sheet = Image.open(path).convert('RGBA')
        pose = path.stem.removeprefix('Akita-')
        frames = [Frame(sheet.crop((x, 0, x + FRAME, FRAME)), pose) for x in range(0, sheet.width, FRAME)]
        for name, paint in COLOURS.items():
            folder = target / ('Dog-2-Akita' if name == 'Red' else f'Dog-2-Akita-{name}')
            folder.mkdir(parents=True, exist_ok=True)
            result = Image.new('RGBA', sheet.size)
            for i, frame in enumerate(frames):
                for (x, y), colour in frame.pixels.items():
                    result.putpixel((i * FRAME + x, y), paint(frame, x, y, colour) + (255,))
            filename = path.name if name == 'Red' else path.name.replace('Akita-', f'Shiba-{name}-')
            result.save(folder / filename)


if __name__ == '__main__':
    if len(sys.argv) not in (1, 3):
        sys.exit('Usage: make_shiba_colours.py [<Akita source> <dogs output>]')
    main(*sys.argv[1:])
