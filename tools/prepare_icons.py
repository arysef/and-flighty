"""Draw Airframe's original adaptive launch icons. Run with Python 3, no dependencies."""
from pathlib import Path

res = Path(__file__).resolve().parents[1] / "app/src/main/res"
styles = ["launcher", "lamps", "atlas", "flip", "spectrum", "swift", "landing"]
root = '<vector xmlns:android="http://schemas.android.com/apk/res/android" xmlns:aapt="http://schemas.android.com/aapt" android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">'
edges = ('M54,22 C56,22 57,25.5 57,29 L57,43 L79.2,57.9 Q80,59 80,64.2 '
         'L57,56 L56,71.4 L64,77.5 L64,80.5 L54,78.3 L44,80.5 L44,77.5 '
         'L52,71.4 L51,56 L28,64.2 Q28,59 28.8,57.9 L51,43 L51,29 C51,25.5 52,22 54,22 Z')
hull = "M54,22 C56,22 57,25.5 57,29 L57,56 L56,71.4 L54,79 L52,71.4 L51,56 L51,29 C51,25.5 52,22 54,22 Z"
arrow = "M54,20 C54.7,20 57,38 58.5,42 L62.5,51 L70,61 L74,69 L59,65 L60,72 L64,76 L57,76 L54,74 L51,76 L44,76 L48,72 L49,65 L34,69 L38,61 L45.5,51 L49.5,42 C51,38 53.3,20 54,20 Z"


def path(data, col, stroke=0):
    style = f'strokeColor="{col}" android:strokeWidth="{stroke}" android:strokeLineJoin="round" android:strokeLineCap="round"' if stroke else f'fillColor="{col}"'
    return f'<path android:pathData="{data}" android:{style}/>'


def rect(x, y, w, h):
    return f"M{x},{y}h{w}v{h}h{-w}Z"


def circle(x, y, r):
    return f"M{x-r},{y}a{r},{r} 0 1,0 {r*2},0a{r},{r} 0 1,0 {-r*2},0Z"


def gradient(data, colors, axis, radial=False):
    if radial:
        x, y, r = axis
        form = f'android:type="radial" android:centerX="{x}" android:centerY="{y}" android:gradientRadius="{r}"'
    else:
        x, y, a, b = axis
        form = f'android:startX="{x}" android:startY="{y}" android:endX="{a}" android:endY="{b}"'
    items = ''.join(f'<item android:offset="{i/(len(colors)-1):.3f}" android:color="{v}"/>' for i, v in enumerate(colors))
    return (f'<path android:pathData="{data}"><aapt:attr name="android:fillColor">'
            f'<gradient {form}>{items}</gradient></aapt:attr></path>')


def turn(angle):
    return f'<group android:rotation="{angle}" android:pivotX="54" android:pivotY="54">'


def badge(s):
    bg = [root]
    fg = [root]
    deep = ["#454750", "#232832", "#101119"]
    if s == "atlas":
        deep = ["#3A5B81", "#142C50", "#080B1B"]
    elif s == "lamps":
        deep = ["#292732", "#111116", "#050508"]
    elif s == "landing":
        deep = ["#3B5E69", "#173941", "#0A1A24"]
    bg.append(gradient(rect(0, 0, 108, 108), deep, (33, 17, 84), True))
    if s == "atlas":
        bg.append(gradient(circle(54, 54, 27), ["#77DCFF", "#217BDA", "#103B95", "#071433"], (42, 36, 47), True))
        bg.append(path(circle(54, 54, 27), "#A2A3D8FB", 1.05))
        bg.append(turn(-25))
        for radius in (10, 21):
            bg.append(path(f"M54,27 a{radius},27 0 1,1 -.01,0Z", "#74A6DAFF", .72))
        for y, r in ((39, 22), (54, 27), (70, 21)):
            bg.append(path(f"M{54-r},{y}q{r},6 {2*r},0", "#80DBF0FF", .84))
        bg.append('</group>')
        bg.append(path("M19,69 C30,56 64,29 87,41 C95,55 35,90 19,69 Z", "#CB74BEFF", 1.3))
    if s == "landing":
        bg.extend([turn(36), path(rect(43, 1, 22, 108), "#8C15202F"),
                   path(rect(44, 1, 20, 108), "#AC919BA1", .96)])
        for y in range(10, 107, 11):
            bg.append(path(rect(53.2, y, 1.6, 6), "#FDDB73"))
        for x in (46,48,60,62):
            bg.append(path(rect(x, 26, 1, 9), "#B0FFFFE0"))
        for x in (42,66):
            for y in range(18, 103, 7):
                bg.append(path(circle(x,y,.86), "#B8C9FEFA"))
        bg.append('</group>')
    if s == "flip":
        bg.extend([path(rect(13, 15, 82, 39), "#2D2E30"), path(rect(13, 55, 82, 40), "#222325"),
                   path("M24,25L84,25M24,83L84,83", "#7A717079", 1.3)])
    if s == "spectrum":
        bg.append(turn(41))
        for i, col in enumerate(("#FF273A", "#FC8E11", "#FFDD22", "#27D764", "#199CFF", "#9E47FB")):
            bg.append(path(rect(33+i*7, 53, 7.02, 72), col))
        bg.append("</group>")
    fg.append(turn(39 if s != "landing" else 36))
    shape = arrow if s == "swift" else edges
    fg += ['<group android:translateX="1.6" android:translateY="2.7">', path(shape, "#84000005", 3.2),
           path(shape, "#91000005"), '</group>']
    metallic = ["#D0DAE2", "#FEFFFF", "#C6CDD4", "#737985"]
    if s == "swift":
        for x in (50, 58):
            fg.append(gradient(f"M{x-2},68 h4 L{x},91 Z", ["#F7FCFF", "#FFAD39", "#F2F23D08", "#00FF2828"], (x, 72, x, 90)))
        fg.append(gradient(shape, ["#E8F1FF","#667186","#313D4B","#8795A4"], (34, 58, 73, 57)))
        fg.append(gradient("M54,20 Q58,40 55,72 L53,72 Q50,40 54,20Z", metallic, (51, 33, 57, 33)))
        fg.append(path("M54,35 q2,2 1,7 h-2 q-1,-5 1,-7Z", "#001C35"))
    else:
        for x in (41.2, 66.8):
            pod = f"M{x-2.2},49.4 q2.2,-2 4.4,0 l-.3,8h-3.8Z"
            fg.append(gradient(pod, metallic, (x-2.2, 49, x+2.2, 49)))
        fg.append(gradient(shape, ["#B4B7BF","#FFFFFF","#F7FBFD","#ADB3BF","#F4F8FF"], (28, 45, 80, 61)))
        fg.append(path("M30,62 L50,54 M58,54 L78,62", "#6D778490", .77))
        fg.append(path("M31,58 L50,46 M58,46 L77,58", "#FFFFFE", .74))
        fg.append(gradient(hull, ["#A4AEB8","#FEFFFF","#FFFFFF","#DBE2EE","#959DA6"], (51.1, 40, 57.3, 40)))
        fg.append(path("M52,27.4 Q54,25.5 56,27.4 L55.5,28.1 Q54,27.1 52.5,28.1Z", "#485A70"))
        fg.append(path("M54,67 L55.1,79 H52.9Z", "#ADB6BD"))
        if s in ("launcher","lamps","landing"):
            for x,col in ((28.4,"FF232D"), (79.6,"10FF77")):
                size=13 if s=="lamps" else 7.3
                fg.append(gradient(circle(x, 60, size), ["#FFFFFFFF","#FF"+col,"#85"+col,"#28"+col,"#00"+col], (x, 60, size), True))
                fg.append(path(circle(x, 60, 1.03), "#FFFFFFFF"))
                if s=="lamps":
                    fg.append(path(f"M{x-7},60h14M{x},55v10", "#9FFFFFFF", .41))
    fg.append("</group>")
    if s=="flip":
        fg.extend([path(rect(0, 53.2, 108, 1.7), "#DD000000"),path(rect(0, 55, 108, .51), "#69858189")])
        for x in (27,80):
            fg.append(path(rect(x, 49, 2.4, 10), "#AAAAB0"))
    for name, contents in (("bg", bg), ("fg", fg)):
        (res / f"drawable/badge_{s}_{name}.xml").write_text("\n".join(contents+["</vector>"])+"\n")
    (res / f"mipmap-anydpi/ic_{s}.xml").write_text(
        '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
        f'    <background android:drawable="@drawable/badge_{s}_bg"/>\n'
        f'    <foreground android:drawable="@drawable/badge_{s}_fg"/>\n'
        '    <monochrome android:drawable="@drawable/airmark"/>\n</adaptive-icon>\n'
    )


for style in styles:
    badge(style)
