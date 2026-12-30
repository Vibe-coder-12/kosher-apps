#!/usr/bin/env python3
"""Draws the icon of an app that holds it only as a drawing (XML), as a picture of 96 pixels.

    python3 -I tools/draw_icon.py <Android build-tools folder> <file.apk> <picture.png>      (to try it out)

The drawing is read with aapt2, written anew as SVG, and made into a picture by rsvg-convert (Debian: librsvg2-bin).
Known: icons in layers (adaptive), vectors with gradients, plain colours, pictures, shapes, insets and layer lists.
Whatever else there is, or anything odd: no picture, rather than a wrong one. The files come from strangers: only
numbers, colours and the letters of paths go into the SVG, and only pictures from inside the APK.
"""
import base64, io, re, subprocess, sys, zipfile
try:
    from PIL import Image
except ImportError:
    Image = None

SIZE = 96
MOST_SVG = 6_000_000    # letters
MOST_SIDE = 2048        # pixels of a picture in the APK
PATH = re.compile(r'[\dMmLlHhVvCcSsQqTtAaZzEe+\-.,\s]*')
NUMBER = re.compile(r'[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?')
DENSITY = {'ldpi': 120, 'mdpi': 160, 'tvdpi': 213, 'hdpi': 240, 'xhdpi': 320, 'xxhdpi': 480, 'xxxhdpi': 640}
ANDROID = {'@0x0106000b': '#ffffffff', '@0x0106000c': '#ff000000', '@0x0106000d': '#00000000',
           '@android:color/white': '#ffffffff', '@android:color/black': '#ff000000', '@android:color/transparent': '#00000000'}


class Unknown(Exception):
    """Something in the drawing that can't be drawn here."""


class Node:
    def __init__(self, name):
        self.name, self.has, self.inside = name, {}, []

    def first(self, *names):
        return next((n for n in self.inside if n.name in names), None)


def tree(printed):
    """What "aapt2 dump xmltree" printed."""
    top, open_ = Node(''), []
    lines = []
    for line in printed.split('\n'):
        if re.match(r'\s*[NEAT]: ', line) or not lines:
            lines.append(line)
        else:                       # a value with a new line in it
            lines[-1] += ' ' + line
    for line in lines:
        m = re.match(r'(\s*)([EA]): (.*)', line)
        if not m:
            continue
        deep = len(m[1])
        if m[2] == 'E':
            node = Node(m[3].split(' (line=')[0].strip())
            while open_ and open_[-1][0] >= deep:
                open_.pop()
            (open_[-1][1] if open_ else top).inside.append(node)
            open_.append((deep, node))
        elif open_:
            a = re.match(r'(?:\S*[:/])?(\w+)(?:\(0x[0-9a-f]+\))?=(.*)', m[3])
            if a:
                raw = re.match(r'"(.*?)"(?: \(Raw: .*)?$', a[2])
                open_[-1][1].has.setdefault(a[1], raw[1] if raw else a[2].split(' (Raw:')[0].strip())
    if not top.inside:
        raise Unknown('nothing in the file')
    return top.inside[0]


class Drawing:
    def __init__(self, tools, apk):
        self.aapt, self.apk, self.zip = tools + '/aapt2', apk, zipfile.ZipFile(apk)
        self.files = set(self.zip.namelist())
        self.found, self.names, self.defs, self.marks, self.steps = {}, {}, [], 0, 0
        now = None
        for line in self.dump('resources').split('\n'):
            m = re.match(r'\s+resource (0x[0-9a-f]{8}) (\S+)', line)
            if m:
                now = self.found.setdefault('@' + m[1], [])
                self.names['@' + m[2]] = now
                continue
            m = re.match(r'\s+\(([^)]*)\) (.+)', line)
            if m and now is not None:
                now.append((m[1], m[2]))

    def dump(self, *what):
        return subprocess.run([self.aapt, 'dump', *what, self.apk], capture_output=True, text=True, errors='replace', timeout=120).stdout

    def xml(self, file):
        return tree(self.dump('xmltree', '--file', file))

    # --- values

    def look_up(self, ref):
        """What a reference stands for: ("file", name, density) or ("value", text, 0)."""
        for _ in range(12):
            if ref in ANDROID:
                return 'value', ANDROID[ref], 0
            some = self.found.get(ref) or self.names.get(ref)
            if not some:
                raise Unknown('no such resource: ' + ref[:60])

            def rank(x):
                words = x[0].split('-')
                level = next((int(w[1:]) for w in words if re.fullmatch(r'v\d+', w)), 0)
                plain = all(not w or w in DENSITY or w in ('anydpi', 'nodpi') or re.fullmatch(r'v\d+', w) for w in words)
                return plain, 'anydpi' in words, max([DENSITY.get(w, 0) for w in words]), level
            config, value = max(some, key=rank)
            m = re.match(r'\(file\) (\S+)', value)
            if m:
                if m[1] not in self.files:
                    raise Unknown('not in the file: ' + m[1][:60])
                return 'file', m[1], max([DENSITY.get(w, 0) for w in config.split('-')]) or 160
            if not value.startswith('@'):
                return 'value', value.strip('"'), 0
            ref = value.split()[0]
        raise Unknown('references in a circle')

    def plain(self, value):
        if value.startswith('@'):
            kind, value, _ = self.look_up(value)
            if kind == 'file':
                raise Unknown('a file where a value should be')
        return value

    def number(self, node, name, other=0.0, whole=None):
        """A number; with `whole` also a part of it, such as 16.7%."""
        if name not in node.has:
            return other
        value = self.plain(node.has[name])
        m = NUMBER.match(value)
        if not m:
            raise Unknown(f'{name} is not a number')
        n = float(m[0])
        if abs(n) > 1e6:
            raise Unknown(f'{name} is too large')
        if '%' in value:
            if whole is None:
                raise Unknown(f'{name} is a part of something')
            return (n if abs(n) <= 1 else n / 100) * whole       # aapt2 writes 20% as 0.200000%
        return n

    def color(self, value):
        """("#rrggbb", how solid)"""
        for _ in range(6):
            if value.startswith('@'):
                kind, value, _ = self.look_up(value)
                if kind == 'file':
                    node = self.xml(value)
                    if node.name != 'selector':
                        raise Unknown('a colour made of ' + node.name[:30])
                    item = self.usual(node)
                    solid = self.number(item, 'alpha', 1.0)
                    c, a = self.color(item.has.get('color', ''))
                    return c, a * solid
            else:
                break
        m = re.fullmatch(r'#([0-9a-fA-F]{2})([0-9a-fA-F]{6})', value)
        if not m:
            raise Unknown('not a colour: ' + value[:40])
        return '#' + m[2], int(m[1], 16) / 255

    @staticmethod
    def usual(node):
        """Of a list for different states: the one for no state."""
        for i in node.inside:
            if i.name == 'item' and not any(k.startswith('state_') and v != 'false' for k, v in i.has.items()):
                return i
        raise Unknown('nothing for the usual state')

    # --- drawing

    def mark(self, made):
        self.marks += 1
        self.defs.append(made.replace('ID', f'd{self.marks}', 1))
        return f'url(#d{self.marks})'

    def paint(self, kind, value, solid, tint):
        """The words of an SVG shape for its `fill` or `stroke`."""
        if value.startswith('@') and value not in ANDROID:
            what, file, _ = self.look_up(value)
            if what == 'file':
                node = self.xml(file)
                if node.name == 'gradient':
                    return f'{kind}="{self.gradient(node, tint)}" {kind}-opacity="{solid:.4f}"'
        c, a = self.color(value)
        return f'{kind}="{tint or c}" {kind}-opacity="{a * solid:.4f}"'

    def stops(self, node, tint=None):
        some = [(self.number(i, 'offset'), i.has.get('color', '')) for i in node.inside if i.name == 'item']
        if not some:
            start, middle, end = (node.has.get(k) for k in ('startColor', 'centerColor', 'endColor'))
            some = [(0, start or '#00000000')] + ([(0.5, middle)] if middle else []) + [(1, end or '#00000000')]
        made = ''
        for at, c in some:
            c, a = self.color(c)
            made += f'<stop offset="{at:.4f}" stop-color="{tint or c}" stop-opacity="{a:.4f}"/>'
        return made

    def gradient(self, node, tint):
        """A gradient of a vector, in the vector's own measure."""
        n = lambda k: f'{self.number(node, k):.4f}'
        kind = int(self.number(node, 'type'))
        spread = {1: 'repeat', 2: 'reflect'}.get(int(self.number(node, 'tileMode')), 'pad')
        if kind == 0:
            return self.mark(f'<linearGradient id="ID" gradientUnits="userSpaceOnUse" spreadMethod="{spread}" x1="{n("startX")}" y1="{n("startY")}" '
                             f'x2="{n("endX")}" y2="{n("endY")}">{self.stops(node, tint)}</linearGradient>')
        if kind == 1:
            return self.mark(f'<radialGradient id="ID" gradientUnits="userSpaceOnUse" spreadMethod="{spread}" cx="{n("centerX")}" cy="{n("centerY")}" '
                             f'r="{n("gradientRadius")}">{self.stops(node, tint)}</radialGradient>')
        raise Unknown('a gradient that goes around')

    def path(self, node):
        d = self.plain(node.has.get('pathData', ''))
        if not PATH.fullmatch(d):
            raise Unknown('odd letters in a path')
        return ' '.join(d.split())

    def vector_part(self, nodes, tint):
        made, after = '', ''
        for node in nodes:
            if node.name == 'clip-path':        # for what comes after it in the same group
                clip = self.mark(f'<clipPath id="ID"><path d="{self.path(node)}"/></clipPath>')
                made, after = made + f'<g clip-path="{clip}">', after + '</g>'
            elif node.name == 'group':
                n = lambda k, o=0.0: self.number(node, k, o)
                x, y = n('pivotX'), n('pivotY')
                made += (f'<g transform="translate({n("translateX") + x:.4f} {n("translateY") + y:.4f}) rotate({n("rotation"):.4f}) '
                         f'scale({n("scaleX", 1):.5f} {n("scaleY", 1):.5f}) translate({-x:.4f} {-y:.4f})">{self.vector_part(node.inside, tint)}</g>')
            elif node.name == 'path':
                if self.number(node, 'trimPathStart') or self.number(node, 'trimPathEnd', 1) != 1:
                    raise Unknown('a path that is shown in part')
                how = [self.paint('fill', node.has['fillColor'], self.number(node, 'fillAlpha', 1), tint) if 'fillColor' in node.has else 'fill="none"']
                if self.number(node, 'fillType') == 1:
                    how.append('fill-rule="evenodd"')
                wide = self.number(node, 'strokeWidth')
                if 'strokeColor' in node.has and wide > 0:
                    how += [self.paint('stroke', node.has['strokeColor'], self.number(node, 'strokeAlpha', 1), tint), f'stroke-width="{wide:.4f}"',
                            f'stroke-linecap="{ {1: "round", 2: "square"}.get(int(self.number(node, "strokeLineCap")), "butt")}"',
                            f'stroke-linejoin="{ {1: "round", 2: "bevel"}.get(int(self.number(node, "strokeLineJoin")), "miter")}"',
                            f'stroke-miterlimit="{max(1, self.number(node, "strokeMiterLimit", 4)):.4f}"']
                made += f'<path d="{self.path(node)}" {" ".join(how)}/>'
            else:
                raise Unknown('in a vector: ' + node.name[:30])
        return made + after

    def picture(self, file, box):
        data = self.zip.read(file)
        if file.endswith('.9.png'):
            raise Unknown('a picture that stretches')
        if Image:
            with Image.open(io.BytesIO(data), formats=['PNG', 'WEBP', 'JPEG']) as p:
                if max(p.size) > MOST_SIDE:
                    raise Unknown('a picture that is too large')
                p = p.convert('RGBA')
                p.thumbnail((432, 432), Image.LANCZOS)
                out = io.BytesIO()
                p.save(out, 'PNG')
                data = out.getvalue()
        elif data[:8] != b'\x89PNG\r\n\x1a\n':
            raise Unknown('Pillow is needed for this picture')
        x, y, w, h = box
        return (f'<image x="{x:.4f}" y="{y:.4f}" width="{w:.4f}" height="{h:.4f}" preserveAspectRatio="none" '
                f'href="data:image/png;base64,{base64.b64encode(data).decode()}"/>')

    @staticmethod
    def rect(box, how, round_=0.0):
        x, y, w, h = box
        return f'<rect x="{x:.4f}" y="{y:.4f}" width="{max(0, w):.4f}" height="{max(0, h):.4f}" rx="{round_:.4f}" {how}/>'

    def draw(self, value, box, deep=0):
        """A reference to something to draw, or a colour."""
        if value.startswith('#') or value in ANDROID:
            return self.rect(box, self.paint('fill', value, 1, None))
        kind, what, _ = self.look_up(value)
        if kind == 'value':
            return self.rect(box, self.paint('fill', what, 1, None))
        return self.node(self.xml(what), box, deep + 1) if what.endswith('.xml') else self.picture(what, box)

    def layer(self, node, box, deep):
        """What an element shows: its "drawable", or what is written inside it."""
        if 'drawable' in node.has:
            return self.draw(node.has['drawable'], box, deep + 1)
        inside = [n for n in node.inside if n.name != 'attr'] or [m for n in node.inside for m in n.inside]
        if len(inside) != 1:
            raise Unknown('nothing in ' + node.name[:30])
        return self.node(inside[0], box, deep + 1)

    def node(self, node, box, deep=0):
        self.steps += 1
        if deep > 12 or self.steps > 200:
            raise Unknown('too many drawings in each other')
        x, y, w, h = box
        if node.name == 'vector':
            wide, high = self.number(node, 'viewportWidth'), self.number(node, 'viewportHeight')
            if wide <= 0 or high <= 0:
                raise Unknown('a vector without a size')
            tint = None
            if 'tint' in node.has:
                tint, a = self.color(node.has['tint'])
                if a < 1 or self.number(node, 'tintMode', 5) != 5:
                    raise Unknown('a tint that is mixed')
            return (f'<svg x="{x:.4f}" y="{y:.4f}" width="{w:.4f}" height="{h:.4f}" viewBox="0 0 {wide:.4f} {high:.4f}" preserveAspectRatio="none" '
                    f'opacity="{self.number(node, "alpha", 1):.4f}">{self.vector_part(node.inside, tint)}</svg>')
        if node.name == 'color':
            return self.rect(box, self.paint('fill', node.has.get('color', ''), 1, None))
        if node.name == 'bitmap':
            if 'tint' in node.has or 'tileMode' in node.has:
                raise Unknown('a picture that is tinted or repeated')
            kind, file, dpi = self.look_up(node.has.get('src', ''))
            if kind != 'file' or file.endswith('.xml'):
                raise Unknown('a picture that is none')
            if int(self.number(node, 'gravity', 119)) != 119:
                if int(self.number(node, 'gravity')) != 17 or not Image:
                    raise Unknown('a picture at one side')
                with Image.open(io.BytesIO(self.zip.read(file))) as p:
                    a, b = p.width * 160 / dpi, p.height * 160 / dpi
                box = x + (w - a) / 2, y + (h - b) / 2, a, b
            return self.picture(file, box)
        if node.name == 'inset':
            all_ = lambda whole: self.number(node, 'inset', 0, whole)
            l, r = (self.number(node, k, all_(w), w) for k in ('insetLeft', 'insetRight'))
            t, b = (self.number(node, k, all_(h), h) for k in ('insetTop', 'insetBottom'))
            return self.layer(node, (x + l, y + t, w - l - r, h - t - b), deep)
        if node.name == 'layer-list':
            made = ''
            for i in node.inside:
                l, t, r, b = (self.number(i, k) for k in ('left', 'top', 'right', 'bottom'))
                one = [x + l, y + t, w - l - r, h - t - b]
                if 'width' in i.has or 'height' in i.has:
                    if int(self.number(i, 'gravity', 17)) != 17:
                        raise Unknown('a layer at one side')
                    for at, size in ((0, 'width'), (1, 'height')):
                        if size in i.has:
                            n = self.number(i, size)
                            one[at] += (one[at + 2] - n) / 2
                            one[at + 2] = n
                elif 'gravity' in i.has and int(self.number(i, 'gravity')) != 119:
                    raise Unknown('a layer in its own size')
                made += self.layer(i, tuple(one), deep)
            return made
        if node.name == 'selector':
            return self.layer(self.usual(node), box, deep)
        if node.name == 'shape':
            return self.shape(node, box)
        if node.name == 'animated-vector':
            return self.layer(node, box, deep)
        raise Unknown('made of ' + node.name[:30])

    def shape(self, node, box):
        x, y, w, h = box
        kind = int(self.number(node, 'shape'))
        if kind > 1:
            raise Unknown('a line or a ring')
        solid, blend, corners, edge = (node.first(k) for k in ('solid', 'gradient', 'corners', 'stroke'))
        size = node.first('size')
        how = 'fill="none"'
        if blend:
            if int(self.number(blend, 'type')) == 0:
                x1, y1, x2, y2 = {0: (0, 0, 1, 0), 45: (0, 1, 1, 0), 90: (0, 1, 0, 0), 135: (1, 1, 0, 0), 180: (1, 0, 0, 0), 225: (1, 0, 0, 1),
                                  270: (0, 0, 0, 1), 315: (0, 0, 1, 1)}[int(self.number(blend, 'angle', 270)) % 360 // 45 * 45]
                fill = self.mark(f'<linearGradient id="ID" x1="{x1}" y1="{y1}" x2="{x2}" y2="{y2}">{self.stops(blend)}</linearGradient>')
            elif int(self.number(blend, 'type')) == 1:
                fill = self.mark(f'<radialGradient id="ID" gradientUnits="userSpaceOnUse" cx="{x + w * self.number(blend, "centerX", .5, 1):.4f}" '
                                 f'cy="{y + h * self.number(blend, "centerY", .5, 1):.4f}" r="{self.number(blend, "gradientRadius", 0, min(w, h)):.4f}">{self.stops(blend)}</radialGradient>')
            else:
                raise Unknown('a gradient that goes around')
            how = f'fill="{fill}"'
        elif solid:
            how = self.paint('fill', solid.has.get('color', ''), 1, None)
        if edge and 'color' in edge.has:
            n = self.number(edge, 'width')
            how += f' {self.paint("stroke", edge.has["color"], 1, None)} stroke-width="{n:.4f}"'
            x, y, w, h = x + n / 2, y + n / 2, w - n, h - n
        if kind == 1:
            return f'<ellipse cx="{x + w / 2:.4f}" cy="{y + h / 2:.4f}" rx="{max(0, w) / 2:.4f}" ry="{max(0, h) / 2:.4f}" {how}/>'
        if corners and any(k != 'radius' for k in corners.has):
            raise Unknown('corners that are not alike')
        return self.rect((x, y, w, h), how, min(self.number(corners, 'radius') if corners else 0, w / 2, h / 2))

    # --- the icon

    def svg(self):
        app = self.xml('AndroidManifest.xml').first('application')
        # Some have none for the app itself, only for the screen that opens
        ref = next((n.has['icon'] for n in [app, *app.inside] if n and 'icon' in n.has), None) if app else None
        if not ref:
            raise Unknown('the app has no icon')
        kind, file, _ = self.look_up(ref)
        if kind == 'file' and file.endswith('.xml'):
            top = self.xml(file)
            if top.name == 'adaptive-icon':     # of the 108 the phone shows the 72 in the middle, with round corners
                layers = [self.layer(n, (0, 0, 108, 108), 0) for k in ('background', 'foreground') if (n := top.first(k))]
                self.defs.append('<clipPath id="corners"><rect x="18" y="18" width="72" height="72" rx="13.5"/></clipPath>')
                view, inside = '18 18 72 72', f'<g clip-path="url(#corners)">{"".join(layers)}</g>'
            else:
                view, inside = '0 0 48 48', self.node(top, (0, 0, 48, 48))
        else:
            view, inside = '0 0 48 48', self.draw(ref, (0, 0, 48, 48))
        made = (f'<svg xmlns="http://www.w3.org/2000/svg" width="{SIZE}" height="{SIZE}" viewBox="{view}">'
                f'<defs>{"".join(self.defs)}</defs>{inside}</svg>')
        if len(made) > MOST_SVG:
            raise Unknown('the drawing is too large')
        return made


def draw(tools, apk):
    """The icon as a PNG file's bytes. Raises an exception that says why, if it can't be drawn."""
    svg = Drawing(tools, apk).svg()
    done = subprocess.run(['rsvg-convert', '-w', str(SIZE), '-h', str(SIZE), '-f', 'png'], input=svg.encode(), capture_output=True, timeout=60)
    if done.returncode or done.stdout[:8] != b'\x89PNG\r\n\x1a\n':
        raise Unknown('rsvg-convert: ' + done.stderr.decode('utf-8', 'replace')[:200])
    if Image:
        with Image.open(io.BytesIO(done.stdout)) as p:
            p = p.convert('RGBA')
            seen = {c[:3] for _, c in p.getcolors(SIZE * SIZE) if c[3] > 128}
            if len(seen) < 2:
                raise Unknown('nothing to be seen on it')
    return done.stdout


if __name__ == '__main__':
    open(sys.argv[3], 'wb').write(draw(sys.argv[1], sys.argv[2]))
