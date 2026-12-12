#!/usr/bin/env python3
"""Render captured Plugin Portal chat components as Minecraft Java client chat PNGs.

    python3 scripts/render-chat.py [build/chat-gallery]

Reads the <scenario>.json files written by `./gradlew :platforms:bukkit:chatGalleryCapture` and writes
<dir>/png/<scenario>.png plus <dir>/png/index.png (a contact sheet).

Python 3 standard library only, so no Pillow is needed. On first run it downloads the official client JAR
and the client's unifont from Mojang's public servers (piston-meta.mojang.com, resources.download.minecraft.net)
and keeps only the font and tooltip files in .cache/minecraft-font/<version>/ (gitignored). Never commit them.
Set MC_VERSION to render with another client version, or MC_VERSION=latest for the newest release.

Client behaviour reproduced (checked against the client classes): GUI scale 2, chat width 320, line height 9,
50% black line background, the grey system-message indicator bar, glyph widths from the rightmost opaque
column, unifont fallback at half-pixel scale, shadow (colour x 0.25, offset 1 or 0.5 for unifont), bold
(second draw +1 or +0.5), italic shear, underline, strikethrough, chat word wrap with a one-space indent on
continuation lines, and nine-slice tooltip sprites.
"""

import io
import json
import os
import struct
import sys
import urllib.request
import zipfile
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CACHE = ROOT / ".cache" / "minecraft-font"
DEFAULT_VERSION = "1.21.11"  # the version the MockBukkit capture reports; MC_VERSION overrides it
MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
RESOURCES = "https://resources.download.minecraft.net"
GNU_UNIFONT = "https://unifoundry.com/pub/unifont/unifont-16.0.04/font-builds/unifont-16.0.04.hex.gz"

SCALE = 2                 # GUI scale
CHAT_WIDTH = 320          # ChatComponent.getWidth() at the default chat width 1.0
LINE_HEIGHT = 9
CHAT_BG_ALPHA = 127       # ARGB.black(textBackgroundOpacity 0.5)
INDICATOR = (0xD0, 0xD0, 0xD0)  # GuiMessageTag.systemSinglePlayer(), used for server system messages
TOOLTIP_WRAP = 480        # max(guiWidth / 2, 200) for a 1920x1080 window at GUI scale 2
UNFOCUSED_LINES, FOCUSED_LINES = 10, 20

NAMED = {
    "black": 0x000000, "dark_blue": 0x0000AA, "dark_green": 0x00AA00, "dark_aqua": 0x00AAAA,
    "dark_red": 0xAA0000, "dark_purple": 0xAA00AA, "gold": 0xFFAA00, "gray": 0xAAAAAA,
    "dark_gray": 0x555555, "blue": 0x5555FF, "green": 0x55FF55, "aqua": 0x55FFFF,
    "red": 0xFF5555, "light_purple": 0xFF55FF, "yellow": 0xFFFF55, "white": 0xFFFFFF,
}
BADGES = [0xFF4F9A, 0xFFA928, 0x3DDC84, 0x3FA9FF, 0xB685FF, 0xFF6E40, 0x00D1C1, 0xFFD60A]


# ---------------------------------------------------------------- PNG

def read_png(data):
    """Decode a non-interlaced PNG to (width, height, [(r, g, b, a), ...])."""
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError("not a PNG")
    pos, idat, plte, trns = 8, bytearray(), None, b""
    while pos < len(data):
        length, kind = struct.unpack(">I4s", data[pos:pos + 8])
        body = data[pos + 8:pos + 8 + length]
        pos += 12 + length
        if kind == b"IHDR":
            w, h, depth, ctype, _, _, interlace = struct.unpack(">IIBBBBB", body)
        elif kind == b"PLTE":
            plte = body
        elif kind == b"tRNS":
            trns = body
        elif kind == b"IDAT":
            idat += body
        elif kind == b"IEND":
            break
    if interlace:
        raise ValueError("interlaced PNG")
    channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}[ctype]
    bits = channels * depth
    stride = (w * bits + 7) // 8
    step = max(1, bits // 8)
    raw = zlib.decompress(bytes(idat))
    rows, prev, i = [], bytearray(stride), 0
    for _ in range(h):
        kind, line = raw[i], bytearray(raw[i + 1:i + 1 + stride])
        i += 1 + stride
        for x in range(stride):
            a = line[x - step] if x >= step else 0
            b = prev[x]
            c = prev[x - step] if x >= step else 0
            if kind == 1:
                line[x] = (line[x] + a) & 255
            elif kind == 2:
                line[x] = (line[x] + b) & 255
            elif kind == 3:
                line[x] = (line[x] + (a + b) // 2) & 255
            elif kind == 4:
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                line[x] = (line[x] + (a if pa <= pb and pa <= pc else b if pb <= pc else c)) & 255
        rows.append(line)
        prev = line
    pixels = []
    for line in rows:
        for x in range(w):
            if depth < 8:
                bit = x * depth
                values = [(line[bit // 8] >> (8 - depth - bit % 8)) & ((1 << depth) - 1)]
            else:
                width = depth // 8
                values = [line[(x * channels + k) * width] for k in range(channels)]
            if ctype == 3:
                idx = values[0]
                pixels.append((plte[idx * 3], plte[idx * 3 + 1], plte[idx * 3 + 2], trns[idx] if idx < len(trns) else 255))
            elif ctype == 0:
                g = values[0] * 255 // ((1 << depth) - 1) if depth < 8 else values[0]
                pixels.append((g, g, g, 255))
            elif ctype == 4:
                pixels.append((values[0], values[0], values[0], values[1]))
            elif ctype == 2:
                pixels.append((values[0], values[1], values[2], 255))
            else:
                pixels.append(tuple(values))
    return w, h, pixels


def write_png(path, w, h, rgb):
    def chunk(kind, body):
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body) & 0xFFFFFFFF)
    stride = w * 3
    raw = b"".join(b"\x00" + bytes(rgb[y * stride:(y + 1) * stride]) for y in range(h))
    data = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) \
        + chunk(b"IDAT", zlib.compress(raw, 6)) + chunk(b"IEND", b"")
    Path(path).write_bytes(data)
    os.chmod(path, 0o644)


# ---------------------------------------------------------------- assets

def download(url):
    request = urllib.request.Request(url, headers={"User-Agent": "chat-gallery-renderer"})
    with urllib.request.urlopen(request, timeout=120) as response:
        return response.read()


def assets():
    """Return the cache folder for the chosen client version, downloading what is missing."""
    version = os.environ.get("MC_VERSION", DEFAULT_VERSION)
    if version != "latest" and (CACHE / version / "ready").exists():
        return CACHE / version
    manifest = json.loads(download(MANIFEST))
    if version == "latest":
        version = manifest["latest"]["release"]
        if (CACHE / version / "ready").exists():
            return CACHE / version
    entry = next((v for v in manifest["versions"] if v["id"] == version), None)
    if entry is None:
        sys.exit(f"Minecraft version {version} is not in Mojang's version manifest")
    folder = CACHE / version
    folder.mkdir(parents=True, exist_ok=True)
    meta = json.loads(download(entry["url"]))
    print(f"Downloading the Minecraft {version} client for its font (cached in {folder.relative_to(ROOT)})")
    with zipfile.ZipFile(io.BytesIO(download(meta["downloads"]["client"]["url"]))) as jar:
        for name in jar.namelist():
            if name.startswith(("assets/minecraft/font/", "assets/minecraft/textures/font/",
                                "assets/minecraft/textures/gui/sprites/tooltip/")) and not name.endswith("/"):
                target = folder / name.removeprefix("assets/minecraft/")
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(jar.read(name))
    objects = json.loads(download(meta["assetIndex"]["url"]))["objects"]
    unifont = objects.get("minecraft/font/include/unifont.json")
    if unifont:
        provider_json = download(f"{RESOURCES}/{unifont['hash'][:2]}/{unifont['hash']}")
        (folder / "font/include/unifont.json").write_bytes(provider_json)
        for provider in json.loads(provider_json)["providers"]:
            if provider.get("type") != "unihex" or provider.get("filter"):
                continue
            key = "minecraft/" + provider["hex_file"].removeprefix("minecraft:")
            obj = objects[key]
            (folder / key.removeprefix("minecraft/")).write_bytes(download(f"{RESOURCES}/{obj['hash'][:2]}/{obj['hash']}"))
    else:
        import gzip
        print("This client has no unifont provider; using GNU Unifont")
        (folder / "font/unifont.hex").write_bytes(gzip.decompress(download(GNU_UNIFONT)))
    (folder / "ready").write_text(version)
    return folder


# ---------------------------------------------------------------- font

class Glyph:
    __slots__ = ("advance", "offset", "texels", "unit", "top", "width")

    def __init__(self, advance, offset=1.0, texels=(), unit=1.0, top=0.0, width=0):
        self.advance = advance  # GUI units
        self.offset = offset    # shadow and bold offset
        self.texels = texels    # [(x, y, alpha)] in texels
        self.unit = unit        # GUI units per texel
        self.top = top          # GUI units below the text origin
        self.width = width      # texel columns, for the console's fixed cells


class Font:
    def __init__(self, folder):
        self.folder = folder
        self.glyphs = {}
        self.masks = {}
        self.unihex = []
        self.load_providers("font/default.json")

    def load_providers(self, ref):
        for provider in json.loads((self.folder / ref).read_text())["providers"]:
            kind = provider["type"]
            if provider.get("filter", {}).get("jp"):
                continue
            if kind == "reference":
                self.load_providers("font/" + provider["id"].removeprefix("minecraft:") + ".json")
            elif kind == "space":
                for char, advance in provider["advances"].items():
                    self.glyphs.setdefault(ord(char), Glyph(advance))
            elif kind == "bitmap":
                self.load_bitmap(provider)
            elif kind == "unihex":
                self.unihex.append((self.folder / provider["hex_file"].removeprefix("minecraft:"), provider.get("size_overrides", [])))
        if not self.unihex and (self.folder / "font/unifont.hex").exists():
            self.unihex.append((self.folder / "font/unifont.hex", []))

    def load_bitmap(self, provider):
        w, h, pixels = read_png((self.folder / "textures" / provider["file"].removeprefix("minecraft:")).read_bytes())
        rows = provider["chars"]
        cw, ch = w // len(rows[0]), h // len(rows)
        scale = provider.get("height", 8) / ch
        ascent = provider["ascent"]
        for row, chars in enumerate(rows):
            for col, char in enumerate(chars):
                cp = ord(char)
                if cp == 0 or cp in self.glyphs:
                    continue
                texels, right = [], 0
                for y in range(ch):
                    for x in range(cw):
                        a = pixels[(row * ch + y) * w + col * cw + x][3]
                        if a:
                            texels.append((x, y, a))
                            right = max(right, x + 1)
                self.glyphs[cp] = Glyph(int(0.5 + right * scale) + 1, 1.0, texels, scale, 7 - ascent, cw)

    def load_unihex(self):
        hexes = []
        for path, overrides in self.unihex:
            if path.suffix == ".zip":
                with zipfile.ZipFile(path) as archive:
                    text = "".join(archive.read(n).decode() for n in archive.namelist() if n.endswith(".hex"))
            else:
                text = path.read_text()
            table = {}
            for line in text.splitlines():
                if ":" in line:
                    cp, bits = line.split(":", 1)
                    table[int(cp, 16)] = bits.strip()
            ranges = [(ord(o["from"]), ord(o["to"]), o["left"], o["right"]) for o in overrides]
            hexes.append((table, ranges))
        self.unihex = hexes

    def tables(self):
        if self.unihex and isinstance(self.unihex[0][0], Path):
            self.load_unihex()
        return self.unihex

    def unihex_glyph(self, cp):
        for table, ranges in self.tables():
            bits = table.get(cp)
            if bits is None:
                continue
            width = len(bits) * 4 // 16
            rows = [int(bits[r * width // 4:(r + 1) * width // 4], 16) for r in range(16)]
            columns = [x for x in range(width) if any(row >> (width - 1 - x) & 1 for row in rows)]
            left, right = (columns[0], columns[-1]) if columns else (0, -1)
            for start, end, l, r in ranges:
                if start <= cp <= end:
                    left, right = l, r
            texels = [(x - left, y, 255) for y, row in enumerate(rows) for x in range(left, right + 1) if row >> (width - 1 - x) & 1]
            return Glyph((right - left + 1) // 2 + 1, 0.5, texels, 0.5, 0.0, width)
        return None

    def glyph(self, cp):
        glyph = self.glyphs.get(cp)
        if glyph is None:
            glyph = self.unihex_glyph(cp)
            if glyph is None:  # the client's missing-glyph box
                texels = [(x, y, 255) for y in range(8) for x in range(5) if x in (0, 4) or y in (0, 7)]
                glyph = Glyph(6, 1.0, texels, 1.0, 0.0, 5)
            self.glyphs[cp] = glyph
        return glyph

    def mask(self, glyph, scale, italic):
        """Screen-pixel coverage of a glyph at the text origin, with the client's italic shear."""
        key = (id(glyph), scale, italic)
        mask = self.masks.get(key)
        if mask is None:
            mask = []
            u = glyph.unit
            for tx, ty, a in glyph.texels:
                y0, y1 = glyph.top + ty * u, glyph.top + (ty + 1) * u
                shear = (1 - 0.25 * (y0 + y1) / 2) if italic else 0.0
                for py in range(round(y0 * scale), round(y1 * scale)):
                    for px in range(round((tx * u + shear) * scale), round(((tx + 1) * u + shear) * scale)):
                        mask.append((px, py, a))
            self.masks[key] = mask
        return mask


# ---------------------------------------------------------------- components

def color_of(value):
    if value is None:
        return None
    if isinstance(value, str):
        return int(value[1:], 16) if value.startswith("#") else NAMED.get(value)
    return value


def flatten(component, style=None):
    """Yield (text, style) runs with the client's style inheritance."""
    style = dict(style or {})
    if isinstance(component, str):
        yield component, style
        return
    if isinstance(component, list):
        if component:
            head = component[0]
            yield from flatten(head, style)
            for sibling in component[1:]:
                yield from flatten(sibling, merge(style, head if isinstance(head, dict) else {}))
        return
    style = merge(style, component)
    if "text" in component:
        text = str(component["text"])
    elif "translate" in component:
        text = component.get("fallback") or component["translate"]
        args = component.get("with", [])
        if args:
            parts = text.split("%s")
            yield parts[0], style
            for i, part in enumerate(parts[1:]):
                if i < len(args):
                    yield from flatten(args[i], style)
                yield part, style
            text = ""
    elif "keybind" in component:
        text = component["keybind"]
    elif "selector" in component:
        text = component["selector"]
    elif "score" in component:
        text = component["score"].get("value", "")
    else:
        text = ""
    if text:
        yield text, style
    for child in component.get("extra", []):
        yield from flatten(child, style)


def merge(style, component):
    if not isinstance(component, dict):
        return style
    out = dict(style)
    for key in ("bold", "italic", "underlined", "strikethrough", "obfuscated"):
        if key in component:
            out[key] = bool(component[key])
    if "color" in component:
        out["color"] = color_of(component["color"])
    click = component.get("click_event") or component.get("clickEvent")
    if click:
        out["click"] = click
    hover = component.get("hover_event") or component.get("hoverEvent")
    if hover:
        out["hover"] = hover
    return out


def chars_of(component, default_color=0xFFFFFF):
    out = []
    for text, style in flatten(component):
        for char in text:
            s = dict(style)
            s.setdefault("color", default_color)
            if s["color"] is None:
                s["color"] = default_color
            out.append((char, s))
    return out


def interaction_key(style):
    if "click" not in style and "hover" not in style:
        return None
    return json.dumps([style.get("click"), style.get("hover")], sort_keys=True)


def advance(font, char, style):
    glyph = font.glyph(ord(char))
    return glyph.advance + (glyph.offset if style.get("bold") else 0)


def wrap(font, chars, max_width, indent):
    """StringSplitter.splitLines: break at the last space past the width, else before the character."""
    lines, start, n = [], 0, len(chars)
    continuation = False
    while start <= n:
        width, last_space, nonzero, split, i = 0.0, -1, False, None, start
        while i < n:
            char, style = chars[i]
            if char == "\n":
                split = i
                break
            if char == " ":
                last_space = i
            w = advance(font, char, style)
            width += w
            if nonzero and width > max_width:
                split = last_space if last_space != -1 else i
                break
            nonzero = nonzero or w != 0
            i += 1
        end = split if split is not None else n
        line = chars[start:end]
        if continuation and indent:
            line = [(" ", {"color": 0xFFFFFF})] + line
        lines.append(line)
        if split is None:
            break
        skip = chars[split][0] in (" ", "\n")
        continuation = chars[split][0] != "\n"
        start = split + 1 if skip else split
    return lines


# ---------------------------------------------------------------- canvas

class Canvas:
    def __init__(self, w, h, color=(0, 0, 0)):
        self.w, self.h = w, h
        self.px = bytearray(bytes(color) * (w * h))

    def blend(self, x, y, color, a=255):
        if 0 <= x < self.w and 0 <= y < self.h and a:
            i = (y * self.w + x) * 3
            if a >= 255:
                self.px[i:i + 3] = color
            else:
                p = self.px
                p[i] = (color[0] * a + p[i] * (255 - a)) // 255
                p[i + 1] = (color[1] * a + p[i + 1] * (255 - a)) // 255
                p[i + 2] = (color[2] * a + p[i + 2] * (255 - a)) // 255

    def fill(self, x0, y0, x1, y1, color, a=255):
        x0, x1 = max(0, x0), min(self.w, x1)
        y0, y1 = max(0, y0), min(self.h, y1)
        if x0 >= x1:
            return
        if a >= 255:
            row = bytes(color) * (x1 - x0)
            for y in range(y0, y1):
                i = (y * self.w + x0) * 3
                self.px[i:i + len(row)] = row
        else:
            for y in range(y0, y1):
                for x in range(x0, x1):
                    self.blend(x, y, color, a)

    def outline(self, x0, y0, x1, y1, color, t=1):
        self.fill(x0, y0, x1, y0 + t, color)
        self.fill(x0, y1 - t, x1, y1, color)
        self.fill(x0, y0, x0 + t, y1, color)
        self.fill(x1 - t, y0, x1, y1, color)

    def paste(self, other, x, y):
        for row in range(other.h):
            if 0 <= y + row < self.h:
                x0, x1 = max(0, x), min(self.w, x + other.w)
                if x0 < x1:
                    src = (row * other.w + (x0 - x)) * 3
                    dst = ((y + row) * self.w + x0) * 3
                    self.px[dst:dst + (x1 - x0) * 3] = other.px[src:src + (x1 - x0) * 3]

    def save(self, path):
        write_png(path, self.w, self.h, self.px)


def rgb(value):
    return ((value >> 16) & 255, (value >> 8) & 255, value & 255)


def shadow_of(value):
    return rgb(((value >> 16 & 255) // 4) << 16 | ((value >> 8 & 255) // 4) << 8 | (value & 255) // 4)


def draw_text(canvas, font, chars, x, y, scale, shadow=True, spans=None):
    """Font.drawInBatch for one line: all shadows first, then the glyphs. x and y are GUI units."""
    layout, cx = [], x
    for char, style in chars:
        glyph = font.glyph(ord(char))
        adv = glyph.advance + (glyph.offset if style.get("bold") else 0)
        layout.append((char, style, glyph, cx, adv))
        if spans is not None:
            spans.append((interaction_key(style), style, cx, cx + adv))
        cx += adv
    passes = [True, False] if shadow else [False]
    for is_shadow in passes:
        for char, style, glyph, gx, adv in layout:
            color = shadow_of(style["color"]) if is_shadow else rgb(style["color"])
            off = glyph.offset if is_shadow else 0.0
            if style.get("obfuscated") and char != " ":
                canvas.fill(round((gx + off) * scale), round((y + off) * scale),
                            round((gx + adv - 1 + off) * scale), round((y + 7 + off) * scale), (0x8A, 0x8A, 0x8A) if not is_shadow else (0x22, 0x22, 0x22))
            else:
                mask = font.mask(glyph, scale, bool(style.get("italic")))
                draws = [0.0, glyph.offset] if style.get("bold") else [0.0]
                for extra in draws:
                    ox, oy = round((gx + off + extra) * scale), round((y + off) * scale)
                    for px, py, a in mask:
                        canvas.blend(ox + px, oy + py, color, a)
            eoff = 1.0 if is_shadow else 0.0
            if style.get("strikethrough"):
                canvas.fill(round((gx - 1 + eoff) * scale), round((y + 3.5 + eoff) * scale),
                            round((gx + adv + eoff) * scale), round((y + 4.5 + eoff) * scale), color)
            if style.get("underlined"):
                canvas.fill(round((gx - 1 + eoff) * scale), round((y + 8 + eoff) * scale),
                            round((gx + adv + eoff) * scale), round((y + 9 + eoff) * scale), color)
    return cx


def text_width(font, chars):
    return sum(advance(font, c, s) for c, s in chars)


def label(text, color=0xFFFFFF, bold=False):
    return [(c, {"color": color, "bold": bold}) for c in text]


# ---------------------------------------------------------------- chat, tooltips, console

def chat_lines(font, messages):
    lines = []
    for message in messages:
        lines.extend(wrap(font, chars_of(message), CHAT_WIDTH, indent=True))
    return lines


def backdrop(canvas):
    """A plain sky-like gradient standing in for the world behind the chat."""
    for y in range(canvas.h):
        t = y / max(1, canvas.h - 1)
        color = (int(0x9B - 0x2A * t), int(0xBC - 0x2A * t), int(0xE4 - 0x30 * t))
        canvas.fill(0, y, canvas.w, y + 1, color)


def render_chat(font, lines, scale, annotate=None):
    """The chat HUD: one 50% black strip per line, the indicator bar, and text at x 4."""
    width = CHAT_WIDTH + 12
    canvas = Canvas((width + 24) * scale, (LINE_HEIGHT * len(lines) + 16) * scale)
    backdrop(canvas)
    ox, oy = 8, 8
    line_spans = []
    for i, line in enumerate(lines):
        top = oy + i * LINE_HEIGHT
        canvas.fill(ox * scale, top * scale, (ox + width) * scale, (top + LINE_HEIGHT) * scale, (0, 0, 0), CHAT_BG_ALPHA)
        canvas.fill(ox * scale, top * scale, (ox + 2) * scale, (top + LINE_HEIGHT) * scale, INDICATOR)
        spans = []
        draw_text(canvas, font, line, ox + 4, top + 1, scale, spans=spans)
        line_spans.append(spans)
    # The default chat shows the newest 10 lines, or 20 while open; mark where older lines scroll away.
    for count in (UNFOCUSED_LINES, FOCUSED_LINES):
        if len(lines) > count:
            y = (oy + (len(lines) - count) * LINE_HEIGHT) * scale
            for x in range((ox + width + 2) * scale, (ox + width + 8) * scale, 2):
                canvas.fill(x, y - 1, x + 1, y, (0x20, 0x20, 0x20))
            draw_text(canvas, font, label(str(count), 0x202020), (ox + width + 9) * scale, y - 4, 1, shadow=False)
    if annotate is not None:
        for i, spans in enumerate(line_spans):
            top = oy + i * LINE_HEIGHT
            groups = []
            for key, style, x0, x1 in spans:
                if key is None:
                    continue
                if groups and groups[-1][0] == key and abs(groups[-1][3] - x0) < 0.01:
                    groups[-1][3] = x1
                else:
                    groups.append([key, style, x0, x1])
            for key, style, x0, x1 in groups:
                number = annotate.number(key, style, i)
                color = rgb(BADGES[(number - 1) % len(BADGES)])
                canvas.outline(round((x0 - 0.5) * scale), top * scale, round((x1 + 0.5) * scale), (top + LINE_HEIGHT) * scale, color)
                annotate.badge(canvas, font, number, round((x0 - 0.5) * scale), top * scale)
    return canvas


class Annotations:
    """Numbers interactive spans in reading order; a span that wraps keeps its number."""

    def __init__(self):
        self.items = []
        self.last = None

    def number(self, key, style, line):
        if self.last and self.last[0] == key and self.last[2] in (line, line - 1):
            self.last = (key, self.last[1], line)
            return self.last[1]
        self.items.append(style)
        self.last = (key, len(self.items), line)
        return len(self.items)

    @staticmethod
    def badge(canvas, font, number, x, y):
        text = label(str(number))
        w = int(text_width(font, text)) + 2
        color = rgb(BADGES[(number - 1) % len(BADGES)])
        canvas.fill(x - 1, y - 5, x + w, y + 5, color)
        draw_text(canvas, font, text, x + 1, y - 4, 1, shadow=False)  # scale 1: units are pixels


def describe_click(click):
    action = click.get("action", "")
    value = click.get("command") or click.get("url") or click.get("value") or click.get("path") or click.get("page", "")
    return {
        "run_command": f"click: run {value}",
        "suggest_command": f"click: suggest {value}",
        "open_url": f"click: open {value}",
        "copy_to_clipboard": f"click: copy {value}",
        "change_page": f"click: change page {value}",
        "open_file": f"click: open file {value}",
    }.get(action, f"click: {action} {value}")


def hover_component(hover):
    if hover.get("action") != "show_text":
        return None
    return hover.get("value", hover.get("contents"))


def tooltip_layout(font, component):
    """ClientTextTooltip lines and the text box size in GUI units."""
    lines = wrap(font, chars_of(component), TOOLTIP_WRAP, indent=False)
    w = max(1, int(max(text_width(font, line) for line in lines)))
    h = 10 * len(lines) - (2 if len(lines) == 1 else 0)
    return lines, w, h


def draw_tooltip(canvas, font, sprites, layout, x, y, scale):
    """TooltipRenderUtil: the nine-slice sprites span the text box plus 12 units; the first line gets 2 extra."""
    lines, w, h = layout
    for sprite in sprites:
        nine_slice(canvas, sprite, x - 12, y - 12, w + 24, h + 24, scale)
    for i, line in enumerate(lines):
        draw_text(canvas, font, line, x, y, scale)
        y += 10 + (2 if i == 0 else 0)


def nine_slice(canvas, sprite, x, y, w, h, scale):
    sw, sh, pixels, border, stretch = sprite

    def source(dx, size, total):
        if dx < border:
            return dx
        if dx >= size - border:
            return total - (size - dx)
        inner = total - 2 * border
        if stretch:
            return border + (dx - border) * inner // max(1, size - 2 * border)
        return border + (dx - border) % inner

    for dy in range(h):
        sy = source(dy, h, sh)
        for dx in range(w):
            r, g, b, a = pixels[sy * sw + source(dx, w, sw)]
            if a:
                canvas.fill((x + dx) * scale, (y + dy) * scale, (x + dx + 1) * scale, (y + dy + 1) * scale, (r, g, b), a)


def load_sprites(folder):
    sprites = []
    for name in ("background", "frame"):
        path = folder / f"textures/gui/sprites/tooltip/{name}.png"
        meta = json.loads((path.parent / f"{name}.png.mcmeta").read_text())["gui"]["scaling"]
        w, h, pixels = read_png(path.read_bytes())
        sprites.append((w, h, pixels, meta["border"], meta.get("stretch_inner", False)))
    return sprites


def render_console(font, messages, scale=1):
    """What the server console prints: one log prefix per message, colours, no hover or click."""
    lines = []
    for message in messages:
        chars = chars_of(message, 0xCCCCCC)
        prefix = label("[12:00:00 INFO]: ", 0xCCCCCC)
        current = list(prefix)
        for char, style in chars:
            if char == "\n":
                lines.append(current)
                current = []
            else:
                current.append((char, style))
        lines.append(current)
    cell, row = 8 * scale, 16 * scale
    cols = max([sum(2 if full_cells(font, ord(c))[1] > 8 else 1 for c, _ in line) for line in lines] + [40])
    canvas = Canvas(cols * cell + 24 * scale, len(lines) * row + 24 * scale, (0x0C, 0x0C, 0x0C))
    for i, line in enumerate(lines):
        x, y = 12 * scale, 12 * scale + i * row
        for char, style in line:
            cells, width = full_cells(font, ord(char))
            span = 2 if width > 8 else 1
            color = rgb(style["color"])
            for extra in ([0, 1] if style.get("bold") else [0]):
                for tx, ty in cells:
                    canvas.fill(x + (tx + extra) * scale, y + ty * scale, x + (tx + extra + 1) * scale, y + (ty + 1) * scale, color)
            if style.get("strikethrough"):
                canvas.fill(x, y + 8 * scale, x + span * cell, y + 9 * scale, color)
            if style.get("underlined"):
                canvas.fill(x, y + 15 * scale, x + span * cell, y + 16 * scale, color)
            x += span * cell
    return canvas


def full_cells(font, cp):
    """Uncropped unifont pixels and cell width, for a terminal's fixed cells."""
    cache = font.masks.setdefault("console", {})
    if cp not in cache:
        cells, width = [], 8
        for table, _ in font.tables():
            bits = table.get(cp)
            if bits:
                width = len(bits) * 4 // 16
                for y in range(16):
                    row = int(bits[y * width // 4:(y + 1) * width // 4], 16)
                    cells += [(x, y) for x in range(width) if row >> (width - 1 - x) & 1]
                break
        cache[cp] = (cells, width)
    return cache[cp]


# ---------------------------------------------------------------- pages

def header(font, title, subtitle, width, scale):
    canvas = Canvas(width, 30 * scale, (0x1E, 0x1F, 0x22))
    draw_text(canvas, font, label(title, 0xFFFFFF), 8, 5, scale)
    draw_text(canvas, font, label(subtitle, 0xAAAAAA), 8, 17, scale)
    return canvas


def section(font, text, width, scale):
    canvas = Canvas(width, 14 * scale, (0x2B, 0x2D, 0x31))
    draw_text(canvas, font, label(text, 0x9EA3AB), 8, 3, scale)
    return canvas


def stack(parts, width, background=(0x2B, 0x2D, 0x31)):
    canvas = Canvas(width, sum(p.h for p in parts), background)
    y = 0
    for part in parts:
        canvas.paste(part, 0, y)
        y += part.h
    return canvas


def render_interactions(font, sprites, items, width, scale):
    """Numbered hover tooltips and click actions, packed into rows."""
    cells = []
    for number, style in enumerate(items, 1):
        parts = []
        if "click" in style:
            parts.append(label(describe_click(style["click"]), 0xFFFFFF))
        hover = style.get("hover")
        tooltip = None
        if hover:
            component = hover_component(hover)
            if component is None:
                parts.append(label(f"hover: {hover.get('action')}", 0xFFFFFF))
            else:
                tooltip = tooltip_layout(font, component)
        badge_text = label(str(number))
        badge_w = int(text_width(font, badge_text)) + 5
        text_x = badge_w + 4
        text_h = max(12, len(parts) * 10 + 2)
        w = text_x + max([int(text_width(font, p)) for p in parts] + [(tooltip[1] + 6) if tooltip else 0]) + 4
        h = text_h + ((tooltip[2] + 10) if tooltip else 0)
        cell = Canvas(w * scale, h * scale, (0x2B, 0x2D, 0x31))
        cell.fill(0, 1 * scale, badge_w * scale, 11 * scale, rgb(BADGES[(number - 1) % len(BADGES)]))
        draw_text(cell, font, badge_text, 3, 2, scale)
        for i, part in enumerate(parts):
            draw_text(cell, font, part, text_x, 2 + i * 10, scale)
        if tooltip:
            draw_tooltip(cell, font, sprites, tooltip, text_x + 4, text_h + 4, scale)
        cells.append(cell)
    rows, row, row_w = [], [], 0
    for cell in cells:
        if row and row_w + cell.w > width - 16 * scale:
            rows.append(row)
            row, row_w = [], 0
        row.append(cell)
        row_w += cell.w + 8 * scale
    if row:
        rows.append(row)
    parts = []
    for row in rows:
        canvas = Canvas(width, max(c.h for c in row) + 4 * scale, (0x2B, 0x2D, 0x31))
        x = 8 * scale
        for cell in row:
            canvas.paste(cell, x, 2 * scale)
            x += cell.w + 8 * scale
        parts.append(canvas)
    return parts


def text_of(component):
    if isinstance(component, str):
        return component
    if not isinstance(component, dict):
        return ""
    return component.get("text", "") + "".join(text_of(c) for c in component.get("extra", []))


def bold_leaks(component, path="message"):
    """Bold that spans a line break: children inherit it, so whole blocks turn bold. Bold is for a short run of text."""
    if isinstance(component, str) or not isinstance(component, dict):
        return []
    children = component.get("extra", [])
    found = [path] if component.get("bold") and "\n" in text_of(component).strip("\n") else []
    for i, child in enumerate(children):
        found += bold_leaks(child, f"{path}.extra[{i}]")
    hover = component.get("hover_event") or component.get("hoverEvent") or {}
    value = hover.get("value") or hover.get("contents")
    if isinstance(value, (dict, list)):
        found += bold_leaks(value if isinstance(value, dict) else {"extra": value}, f"{path}.hover")
    return found


def render_scenario(font, sprites, scenario):
    messages = scenario["messages"]
    console = scenario["sender"] == "console"
    who = "Console" if console else "Player (op)"
    subtitle = f"{who}  {scenario['command']}"
    if console:
        body = render_console(font, messages, scale=1) if messages else None
        width = max(body.w if body else 0, 360 * SCALE)
        parts = [header(font, scenario["title"], subtitle, width, SCALE), section(font, "Server console", width, SCALE)]
        if body:
            parts.append(body)
        if scenario.get("note"):
            parts.append(section(font, scenario["note"], width, SCALE))
        return stack(parts, width), (body or Canvas(10, 10))
    lines = chat_lines(font, messages) if messages else [[]]
    clean = render_chat(font, lines, SCALE)
    notes = Annotations()
    annotated = render_chat(font, lines, SCALE, annotate=notes)
    tooltips = []
    width = max(clean.w, 660 * SCALE)
    parts = [header(font, scenario["title"], subtitle, width, SCALE), section(font, "In game, GUI scale 2" + ("  (marks 10 / 20: lines visible with chat closed / open)" if len(lines) > UNFOCUSED_LINES else ""), width, SCALE), clean]
    if scenario.get("note"):
        parts.append(section(font, scenario["note"], width, SCALE))
    if notes.items:
        parts += [section(font, "Hover and click targets", width, SCALE), annotated,
                  section(font, "What each target does", width, SCALE)]
        parts += render_interactions(font, sprites, notes.items, width, SCALE)
    thumb = render_chat(font, lines, 1)
    return stack(parts, width), thumb


def contact_sheet(font, entries, out):
    columns, cell_w, max_h = 4, 360, 240
    rows = [entries[i:i + columns] for i in range(0, len(entries), columns)]
    row_heights = [max(min(t.h, max_h) for _, t in row) + 26 for row in rows]
    sheet = Canvas(columns * cell_w + 16, sum(row_heights) + 16, (0x1E, 0x1F, 0x22))
    y = 8
    for row, rh in zip(rows, row_heights):
        for i, (scenario, thumb) in enumerate(row):
            x = 8 + i * cell_w
            draw_text(sheet, font, label(scenario["id"], 0xFFFFFF), x + 4, y + 4, 1)
            draw_text(sheet, font, label(scenario["command"][:52], 0x9EA3AB), x + 4, y + 13, 1)
            crop = Canvas(min(thumb.w, cell_w - 8), min(thumb.h, max_h))
            for row_px in range(crop.h):
                src = row_px * thumb.w * 3
                crop.px[row_px * crop.w * 3:(row_px + 1) * crop.w * 3] = thumb.px[src:src + crop.w * 3]
            sheet.paste(crop, x, y + 24)
        y += rh
    sheet.save(out / "index.png")


def main():
    folder = Path(sys.argv[1] if len(sys.argv) > 1 else ROOT / "platforms/bukkit/build/chat-gallery").resolve()
    index_file = folder / "index.json"
    if not index_file.exists():
        sys.exit(f"No captures in {folder}. Run ./gradlew :platforms:bukkit:chatGalleryCapture first.")
    fonts = assets()
    font = Font(fonts)
    sprites = load_sprites(fonts)
    out = folder / "png"
    out.mkdir(exist_ok=True)
    entries = []
    leaks = []
    for item in json.loads(index_file.read_text())["scenarios"]:
        scenario = json.loads((folder / f"{item['id']}.json").read_text())
        for i, message in enumerate(scenario["messages"]):
            leaks += [f"{scenario['id']}: {where}" for where in bold_leaks(message, f"message[{i}]")]
        page, thumb = render_scenario(font, sprites, scenario)
        page.save(out / f"{scenario['id']}.png")
        entries.append((scenario, thumb))
        print(f"{out.relative_to(ROOT) if out.is_relative_to(ROOT) else out}/{scenario['id']}.png")
    contact_sheet(font, entries, out)
    print(f"{len(entries)} scenarios rendered; contact sheet: {out / 'index.png'}")
    if leaks:
        print("Bold set on components with children (their children inherit it):", *leaks, sep="\n  ")
        sys.exit(1)


if __name__ == "__main__":
    main()
