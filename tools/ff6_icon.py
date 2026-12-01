"""The FF6Recomp app icon and README banner, drawn from one list of shapes.

An original drawing: a steampunk walker in dark iron and brass (tall exhaust pipes, a violet glass
orb, reverse-jointed legs) on a brass-rimmed base under falling snow, ridden by a glowing,
pink-winged figure with streaming hair.

Writes:
  android/app/src/main/res/drawable/ic_launcher_{background,foreground,monochrome}.xml
  android/app/src/main/res/mipmap-anydpi-v26/ic_launcher{,_round}.xml
  docs/images/icon.svg, docs/images/banner.svg
With --png, a headless Chromium browser (Edge or Chrome) renders docs/images/banner.png from
banner.svg (the README shows the PNG; the title font is Bahnschrift, from Windows).

usage: python -I tools/ff6_icon.py [--png <msedge.exe or chrome.exe>]
The canvas is Android's adaptive icon: 108x108, of which launchers show the middle 72x72.
"""
import math
import os
import random
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "android", "app", "src", "main", "res")
DOCS = os.path.join(ROOT, "docs", "images")


# ---- shapes -----------------------------------------------------------------------------------

def circle(cx, cy, r):
    return f"M{cx - r:.2f},{cy:.2f} a{r:.2f},{r:.2f} 0 1,0 {2 * r:.2f},0 a{r:.2f},{r:.2f} 0 1,0 {-2 * r:.2f},0 Z"


def ellipse(cx, cy, rx, ry):
    return f"M{cx - rx:.2f},{cy:.2f} a{rx:.2f},{ry:.2f} 0 1,0 {2 * rx:.2f},0 a{rx:.2f},{ry:.2f} 0 1,0 {-2 * rx:.2f},0 Z"


def lin(x1, y1, x2, y2, *stops):
    return ("linear", (x1, y1, x2, y2), stops)


def rad(cx, cy, r, *stops):
    return ("radial", (cx, cy, r), stops)


BG, FG = [], []          # (path, fill, alpha, stroke, stroke width, in the monochrome layer)


def bg(d, fill, alpha=1.0):
    BG.append((d, fill, alpha, None, 0, False))


def fg(d, fill=None, alpha=1.0, stroke=None, sw=0.0, mono=True):
    FG.append((d, fill, alpha, stroke, sw, mono))


IRON = lin(0, 40, 0, 78, (0, "#4A5266"), (0.5, "#262B38"), (1, "#0E1118"))
BRASS = "#C9A24A"
BRASS_DARK = "#7A5A28"

# sky: night to violet dusk, a pink glow behind the rider, snow
bg("M0,0 H108 V108 H0 Z", lin(0, 0, 0, 108, (0, "#0B0820"), (0.45, "#241042"), (0.78, "#4A1A54"), (1, "#6A2457")))
bg(circle(60, 36, 42), rad(60, 36, 42, (0, "#FF7AD0", 0.5), (0.45, "#B04CC0", 0.2), (1, "#6A2457", 0)))
random.seed(6)
for _ in range(46):
    x, y, r = random.uniform(6, 102), random.uniform(6, 98), random.uniform(0.35, 0.95)
    bg(circle(x, y, r), "#FFFFFF", random.uniform(0.25, 0.75))

# Everything in the foreground is drawn on a 108x108 sheet and shrunk about its middle
# (FG_SCALE) so the wing tips and the stacks stay inside a launcher's round or squircle mask.
FG_SCALE, FG_PIVOT = 0.9, (54, 56)

# the base: a dark plinth with a brass rim
fg(ellipse(54, 87.5, 33, 7), lin(0, 80, 0, 95, (0, "#2A2018"), (1, "#0A0705")))
fg(ellipse(54, 85, 33, 6.4), lin(0, 78.6, 0, 91.4, (0, "#3E2E1E"), (1, "#16100B")))
fg(ellipse(54, 85, 33, 6.4), None, 1, BRASS, 1.0, mono=False)
fg(ellipse(54, 85, 27.5, 4.5), None, 0.55, BRASS_DARK, 0.55, mono=False)

# exhaust stacks rising behind the hull, each with a flared mouth and brass bands
for x, top, w in ((23.5, 25.0, 3.4), (29.5, 16.0, 4.0), (35.5, 22.0, 3.2)):
    fg(f"M{x - w / 2:.2f},{top + 3.5:.2f} L{x + w / 2:.2f},{top + 3.5:.2f} L{x + w / 2:.2f},66 L{x - w / 2:.2f},66 Z",
       lin(x - w / 2, 0, x + w / 2, 0, (0, "#3A2A16"), (0.45, "#B88E46"), (1, "#4A3418")))
    fg(f"M{x - w * 1.25:.2f},{top:.2f} L{x + w * 1.25:.2f},{top:.2f} L{x + w / 2:.2f},{top + 4.5:.2f} "
       f"L{x - w / 2:.2f},{top + 4.5:.2f} Z", lin(x - w, 0, x + w, 0, (0, "#5A4220"), (0.5, "#EBCB7C"), (1, "#5A4220")))
    for b in (top + 11, top + 22):
        fg(f"M{x - w / 2 - 0.5:.2f},{b:.2f} h{w + 1:.2f} v1.4 h{-(w + 1):.2f} Z", BRASS, mono=False)


# legs: armoured thigh, brass knee, shin, a clawed foot
def leg(hx, hy, kx, ky, fx, fy):
    fg(f"M{hx - 4:.2f},{hy:.2f} L{hx + 4:.2f},{hy:.2f} L{kx + 3:.2f},{ky:.2f} L{kx - 3:.2f},{ky:.2f} Z", IRON)
    fg(f"M{kx - 2.4:.2f},{ky:.2f} L{kx + 2.4:.2f},{ky:.2f} L{fx + 2:.2f},{fy - 2.5:.2f} L{fx - 2:.2f},{fy - 2.5:.2f} Z", IRON)
    fg(circle(kx, ky, 3.0), lin(kx - 2.5, ky - 2.5, kx + 2.5, ky + 2.5, (0, "#F5DC94"), (1, BRASS_DARK)))
    fg(circle(kx, ky, 1.1), "#3A2A16", mono=False)
    fg(f"M{fx - 6:.2f},{fy + 0.8:.2f} Q{fx:.2f},{fy - 4:.2f} {fx + 6.5:.2f},{fy + 0.8:.2f} L{fx + 8:.2f},{fy + 2.4:.2f} "
       f"L{fx + 4:.2f},{fy + 1.6:.2f} L{fx:.2f},{fy + 2.4:.2f} L{fx - 7:.2f},{fy + 2.4:.2f} Z",
       lin(0, fy - 4, 0, fy + 2.4, (0, "#5E667C"), (1, "#151820")))


leg(43, 62, 36.5, 72, 42, 82.5)
leg(64, 62, 58, 72.5, 65, 82.5)

# the hull: a rounded armoured body with a cockpit on top; the head reaches right
HULL = ("M28.5,60 C28,50 35,43 46,41.2 L60,39.6 C67,39.4 72,41.4 74.5,44.5 L87,47.4 C90,48.3 91,51 89.8,53.6 "
        "L87,57.4 L78.5,58.6 C76.5,63.5 70.5,67.2 62,67.8 L39,67.8 C32.5,67.8 28.8,65 28.5,60 Z")
fg(HULL, IRON)
fg("M32.5,57 C33,49.5 39,45.2 47.5,44.2 L59,43 C64,42.8 67.5,43.6 70,45.4", None, 1, BRASS, 1.0, mono=False)
fg("M33,64.5 L70,64.5", None, 0.85, BRASS_DARK, 0.8, mono=False)
fg("M74.5,44.5 L87,47.4 C90,48.3 91,51 89.8,53.6 L87,57.4 L78.5,58.6 C77.5,53.5 76.5,48.5 74.5,44.5 Z",
   lin(74, 44, 90, 58, (0, "#646E86"), (0.5, "#323848"), (1, "#141820")))                         # the head
fg("M78.5,58.6 L87,57.4 L85.6,60.6 L79.2,61.6 Z", "#0E1016")                                       # its jaw
fg("M85.6,47 L95,43 L89.8,49.2 Z", lin(86, 49, 95, 43, (0, BRASS_DARK), (0.6, "#EBCB7C"), (1, "#FFF0C0")))  # horn
fg("M55.5,44 L55,64 M69,45.6 L68.5,64", None, 0.6, BRASS_DARK, 0.7, mono=False)                  # plate seams
fg("M77,46.2 L88.4,49 M78.6,55.6 L88.2,54.6", None, 0.95, BRASS, 0.7, mono=False)
fg("M79.2,50.4 L87.2,51.2 L86.8,52.6 L79.4,52 Z", "#2A0E0A", mono=False)                            # visor slit
fg(circle(84, 51.6, 3.4), rad(84, 51.6, 3.4, (0, "#FF5A3C", 0.85), (1, "#FF5A3C", 0)), mono=False)
fg("M80.5,51 L86.4,51.6 L86.2,52.2 L80.6,51.8 Z", "#FFD2B0", mono=False)
for x in (40, 46.5, 53, 59.5, 66):                                                                 # rivets
    fg(circle(x, 54.5, 0.8), "#E8C878", 0.9, mono=False)
fg("M55,40.4 C57.5,36.4 67,36 70.8,41", None, 1, "#E8C878", 1.2, mono=False)                       # cockpit rim

# the violet glass orb on the flank, in a brass ring
fg(circle(45, 59, 6.2), lin(39, 53, 51, 65, (0, "#F5DC94"), (1, BRASS_DARK)))
fg(circle(45, 59, 5.0), rad(43.4, 57.2, 6, (0, "#EFE6FF"), (0.3, "#A586FF"), (0.72, "#4A2BB0"), (1, "#1E1050")))
fg(circle(43.3, 57.0, 1.2), "#FFFFFF", 0.85, mono=False)

# the rider: a glow, four wings, streaming hair, a pink figure holding a fine blade forward
fg(circle(62, 32, 16), rad(62, 32, 16, (0, "#FFD6F0", 0.6), (0.5, "#FF7AD0", 0.25), (1, "#FF7AD0", 0)), mono=False)
WING = lin(60, 34, 34, 8, (0, "#FFB8E8", 0.95), (0.55, "#D27AF0", 0.72), (1, "#7A5CFF", 0.3))
WING_LOW = lin(60, 36, 36, 34, (0, "#FFB8E8", 0.85), (1, "#8A6CFF", 0.25))
fg("M59.5,35.5 C52,31 43,30.5 35.5,33.5 C42,36.5 51,38 59,37.5 Z", WING_LOW)                       # lower wings
fg("M60,36.5 C54,35.5 47,37 41.5,41 C48.5,41.5 54.5,40 60.2,38 Z", WING_LOW)
fg("M60,34 C54,27 44,20.5 30,17.5 C34,25 44,31.5 59,35.8 Z", WING)                                 # upper wings
fg("M60.8,33.6 C57.5,25.5 52,18 43,13.5 C43.5,22 49,29 59.8,35.6 Z", WING)
fg("M60,34 C52,28 42,22 32.5,19 M60.8,33.6 C56.5,26.5 51,19.8 44.5,15.6 M59.5,35.5 C52,32.4 44,32 38,33.6",
   None, 0.75, "#FFE6F7", 0.4, mono=False)
fg("M65.6,27.6 C62.5,24.4 56.5,24.6 52,28 C47.5,31.4 43,31.4 38.5,29.6 C42.5,33.6 48.5,34.6 54,32.6 "
   "C57.5,31.4 59.8,31.6 61.2,33.2 Z", lin(66, 25, 39, 31, (0, "#D2FFE0"), (0.5, "#8BE6B0"), (1, "#6FD6C8", 0.15)))  # hair
fg("M57.4,41.2 C57.8,35.6 59.6,32.4 63,31.8 C66.4,32.4 68.2,35.6 67.6,41.2 Z",
   lin(0, 32, 0, 41.5, (0, "#FFE4F4"), (1, "#E0569E")))                                             # body
fg("M65.6,35.2 C68,34.4 70,33.2 72,31.6 L72.8,32.6 C71,34.4 68.6,36 66.2,36.8 Z", "#FFD6EE")         # arm
fg("M72.2,32 L92,19.5", None, 0.95, "#FFF0FA", 0.5, mono=False)                                     # the blade
fg(circle(92, 19.5, 1.6), rad(92, 19.5, 1.6, (0, "#FFFFFF", 0.95), (1, "#FF9AD8", 0)), mono=False)
fg(circle(63.2, 28.4, 3.4), rad(62.4, 27.4, 3.8, (0, "#FFF6FB"), (1, "#F3A6CF")))                   # head
fg("M66.4,26.6 C65.4,24.2 61.6,23.6 59.6,26 C61.6,25.2 64,25.4 66.4,26.6 Z", "#D2FFE0")              # fringe


# ---- writers ----------------------------------------------------------------------------------

def argb(color, alpha=1.0):
    return "#%02X%s" % (round(alpha * 255), color[1:].upper())


def svg_shapes(shapes, ids, mono=False):
    defs, body = [], []
    for d, fill, alpha, stroke, sw, in_mono in shapes:
        if mono and not in_mono:
            continue
        if stroke:
            body.append(f'<path fill="none" stroke="{"#FFFFFF" if mono else stroke}" stroke-opacity="{alpha:.3f}" '
                        f'stroke-width="{sw}" stroke-linecap="round" stroke-linejoin="round" d="{d}"/>')
            continue
        if mono:
            body.append(f'<path fill="#FFFFFF" d="{d}"/>')
        elif isinstance(fill, tuple):
            gid = f"g{len(ids)}"
            ids.append(gid)
            kind, geo, stops = fill
            st = "".join(f'<stop offset="{s[0]}" stop-color="{s[1]}" stop-opacity="{s[2] if len(s) > 2 else 1}"/>' for s in stops)
            if kind == "linear":
                defs.append(f'<linearGradient id="{gid}" gradientUnits="userSpaceOnUse" x1="{geo[0]}" y1="{geo[1]}" '
                            f'x2="{geo[2]}" y2="{geo[3]}">{st}</linearGradient>')
            else:
                defs.append(f'<radialGradient id="{gid}" gradientUnits="userSpaceOnUse" cx="{geo[0]}" cy="{geo[1]}" '
                            f'r="{geo[2]}">{st}</radialGradient>')
            body.append(f'<path fill="url(#{gid})" fill-opacity="{alpha:.3f}" d="{d}"/>')
        else:
            body.append(f'<path fill="{fill}" fill-opacity="{alpha:.3f}" d="{d}"/>')
    return defs, body


def icon_svg(size=216, clip=True):
    ids = []
    d1, b1 = svg_shapes(BG, ids)
    d2, b2 = svg_shapes(FG, ids)
    px, py = FG_PIVOT
    head = f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="18 18 72 72" width="{size}" height="{size}">'
    clipdef = '<clipPath id="c"><rect x="18" y="18" width="72" height="72" rx="16"/></clipPath>' if clip else ""
    return (head + clipdef + "<defs>" + "".join(d1 + d2) + "</defs>"
            + ('<g clip-path="url(#c)">' if clip else "<g>") + "\n".join(b1)
            + f'\n<g transform="translate({px} {py}) scale({FG_SCALE}) translate({-px} {-py})">\n'
            + "\n".join(b2) + "</g></g></svg>\n")


def vector_xml(shapes, mono=False, scaled=False):
    out = ['<?xml version="1.0" encoding="utf-8"?>',
           '<!-- Generated by tools/ff6_icon.py; edit the shapes there. -->',
           '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
           '    xmlns:aapt="http://schemas.android.com/aapt"',
           '    android:width="108dp" android:height="108dp"',
           '    android:viewportWidth="108" android:viewportHeight="108">']
    if scaled:
        out.append(f'  <group android:pivotX="{FG_PIVOT[0]}" android:pivotY="{FG_PIVOT[1]}" '
                   f'android:scaleX="{FG_SCALE}" android:scaleY="{FG_SCALE}">')
    for d, fill, alpha, stroke, sw, in_mono in shapes:
        if mono and not in_mono:
            continue
        if stroke:
            out.append(f'    <path android:pathData="{d}" android:strokeColor="{argb("#FFFFFF" if mono else stroke, alpha)}" '
                       f'android:strokeWidth="{sw}" android:strokeLineCap="round" android:strokeLineJoin="round"/>')
        elif mono:
            out.append(f'    <path android:pathData="{d}" android:fillColor="#FFFFFFFF"/>')
        elif isinstance(fill, tuple):
            kind, geo, stops = fill
            if kind == "linear":
                g = (f'android:type="linear" android:startX="{geo[0]}" android:startY="{geo[1]}" '
                     f'android:endX="{geo[2]}" android:endY="{geo[3]}"')
            else:
                g = f'android:type="radial" android:centerX="{geo[0]}" android:centerY="{geo[1]}" android:gradientRadius="{geo[2]}"'
            items = "".join(f'\n                <item android:offset="{s[0]}" android:color="{argb(s[1], s[2] if len(s) > 2 else 1)}"/>'
                            for s in stops)
            out.append(f'    <path android:pathData="{d}" android:fillAlpha="{alpha:.3f}">\n'
                       f'        <aapt:attr name="android:fillColor">\n            <gradient {g}>{items}\n'
                       f'            </gradient>\n        </aapt:attr>\n    </path>')
        else:
            out.append(f'    <path android:pathData="{d}" android:fillColor="{argb(fill, alpha)}"/>')
    if scaled:
        out.append("  </group>")
    out.append("</vector>")
    return "\n".join(out) + "\n"


def banner_svg():
    icon = icon_svg(320).replace('<svg xmlns="http://www.w3.org/2000/svg"', '<svg x="96" y="160"')
    return f"""<svg xmlns="http://www.w3.org/2000/svg" width="1280" height="640" viewBox="0 0 1280 640">
<defs>
 <linearGradient id="bgv" x1="0" y1="0" x2="0" y2="640" gradientUnits="userSpaceOnUse">
  <stop offset="0" stop-color="#0A0814"/><stop offset="0.6" stop-color="#120A1E"/><stop offset="1" stop-color="#2E1236"/>
 </linearGradient>
 <radialGradient id="aura" cx="256" cy="640" r="600" gradientUnits="userSpaceOnUse">
  <stop offset="0" stop-color="#FF7AD0" stop-opacity="0.22"/><stop offset="1" stop-color="#FF7AD0" stop-opacity="0"/>
 </radialGradient>
 <filter id="glow" x="-30%" y="-30%" width="160%" height="160%"><feGaussianBlur stdDeviation="18"/></filter>
 <filter id="tglow" x="-20%" y="-40%" width="140%" height="180%"><feGaussianBlur stdDeviation="9"/></filter>
</defs>
<rect width="1280" height="640" fill="url(#bgv)"/>
<rect width="1280" height="640" fill="url(#aura)"/>
<rect x="96" y="160" width="320" height="320" rx="71" fill="#FF7AD0" opacity="0.45" filter="url(#glow)"/>
{icon}
<rect x="96.5" y="160.5" width="319" height="319" rx="71" fill="none" stroke="#F3A6CF" stroke-opacity="0.45" stroke-width="2"/>
<g font-family="Bahnschrift, 'DIN Alternate', 'Arial Narrow', sans-serif" font-weight="700">
 <text x="470" y="262" font-size="86" fill="#F2F0F7" font-stretch="condensed">FINAL FANTASY <tspan fill="#FF9AD8">VI</tspan></text>
 <text x="470" y="262" font-size="86" fill="#FF9AD8" opacity="0.5" filter="url(#tglow)" font-stretch="condensed">
  <tspan fill-opacity="0">FINAL FANTASY </tspan>VI</text>
 <text x="474" y="334" font-size="34" fill="#FF9AD8" letter-spacing="13">NATIVE ANDROID RECOMP</text>
</g>
<g font-family="Bahnschrift, 'Segoe UI', sans-serif" font-weight="600">
 <text x="474" y="398" font-size="25" fill="#E6E2EE">The 2015 Steam game, recompiled to native ARM64. No emulator.</text>
 <text x="474" y="444" font-size="21" fill="#C9A6FF">AYN Thor dual screen · Atma Weapon mods · bring your own game</text>
</g>
</svg>
"""


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def main():
    write(os.path.join(RES, "drawable", "ic_launcher_background.xml"), vector_xml(BG))
    write(os.path.join(RES, "drawable", "ic_launcher_foreground.xml"), vector_xml(FG, scaled=True))
    write(os.path.join(RES, "drawable", "ic_launcher_monochrome.xml"), vector_xml(FG, mono=True, scaled=True))
    adaptive = ('<?xml version="1.0" encoding="utf-8"?>\n'
                '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
                '    <background android:drawable="@drawable/ic_launcher_background"/>\n'
                '    <foreground android:drawable="@drawable/ic_launcher_foreground"/>\n'
                '    <monochrome android:drawable="@drawable/ic_launcher_monochrome"/>\n'
                '</adaptive-icon>\n')
    write(os.path.join(RES, "mipmap-anydpi-v26", "ic_launcher.xml"), adaptive)
    write(os.path.join(RES, "mipmap-anydpi-v26", "ic_launcher_round.xml"), adaptive)
    write(os.path.join(DOCS, "icon.svg"), icon_svg())
    write(os.path.join(DOCS, "banner.svg"), banner_svg())
    if "--png" in sys.argv:
        browser = sys.argv[sys.argv.index("--png") + 1]
        profile = os.path.join(os.environ.get("TEMP", "."), "ff6_icon_browser")
        for name, w, h in (("banner", 1280, 640),):
            subprocess.run([browser, "--headless", "--disable-gpu", "--hide-scrollbars",
                            f"--user-data-dir={profile}", f"--window-size={w},{h}",
                            f"--screenshot={os.path.join(DOCS, name + '.png')}",
                            "file:///" + os.path.join(DOCS, name + ".svg").replace("\\", "/")],
                           check=True, capture_output=True)
    print("icon:", len(BG), "background and", len(FG), "foreground shapes")


if __name__ == "__main__":
    main()
