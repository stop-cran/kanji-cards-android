"""Synthetic handwritten kana generator (knowledge-only shapes)."""
import json, math, random, os
from PIL import Image, ImageDraw, ImageFont

OUT = os.path.dirname(os.path.abspath(__file__))
rng = random.Random(20261208)

# Glyph skeletons in a 0..100 box, y down. A point (x, y, 1) is a sharp corner.
G = {
 'か': [[(15,38),(40,35),(71,31,1),(72,45),(70,62),(62,80),(54,90),(47,84)],
        [(45,10),(42,40),(35,65),(25,90)],
        [(80,32),(85,43),(90,56)]],
 'き': [[(25,28),(50,26),(72,22)], [(20,47),(50,44),(78,40)],
        [(38,8),(50,38),(66,64)], [(32,68),(38,82),(54,90),(74,91)]],
 'く': [[(68,8),(50,28),(30,50,1),(48,70),(70,92)]],
 'さ': [[(20,35),(50,30),(80,25)], [(40,8),(52,35),(68,62)], [(34,68),(40,83),(57,90),(76,90)]],
 'し': [[(32,8),(30,40),(31,68),(40,86),(55,90),(70,82),(82,66)]],
 'す': [[(12,30),(50,28),(88,26)],
        [(54,8),(55,30),(55,48),(50,56),(44,56),(43,50),(48,46),(55,50),(57,62),(54,76),(44,92)]],
 'て': [[(12,25),(45,22),(85,16,1),(62,30),(48,45),(44,62),(50,80),(64,90),(76,91)]],
 'と': [[(32,12),(36,30),(42,48)], [(78,36),(58,44),(40,56),(33,70),(40,84),(58,90),(82,88)]],
 'は': [[(20,12),(18,40),(17,65),(22,90)], [(38,36),(62,34),(85,30)],
        [(62,10),(64,40),(64,70),(58,82),(46,88),(38,84),(42,76),(56,76),(70,82),(86,92)]],
 'ふ': [[(44,12),(52,18),(58,26)], [(48,32),(58,44),(60,58),(52,74),(42,84),(36,78)],
        [(22,58),(14,70),(8,84)], [(74,58),(84,70),(92,82)]],
 'へ': [[(8,62),(22,46),(34,34,1),(52,50),(72,66),(92,82)]],
 'む': [[(18,30),(42,28),(64,25)],
        [(40,8),(40,35),(40,56),(33,65),(26,60),(31,51),(42,57),(42,74),(48,88),(62,90),(75,84),(80,68)],
        [(78,34),(84,42),(90,52)]],
 'や': [[(10,52),(40,42),(68,32),(86,36),(86,50),(72,58)], [(18,16),(23,24),(28,32)],
        [(46,6),(52,40),(58,70),(62,96)]],
 'ゆ': [[(22,22),(20,45),(19,72,1),(26,56),(36,44),(54,36),(73,40),(82,55),(76,70),(60,76),(48,72)],
        [(52,10),(55,38),(55,62),(50,80),(40,94)]],
 'カ': [[(14,34),(50,32),(80,30,1),(78,55),(72,78),(64,92),(56,86)], [(46,8),(44,40),(36,66),(20,92)]],
 'キ': [[(20,34),(50,31),(80,27)], [(12,60),(50,55),(88,50)], [(40,8),(48,40),(56,70),(62,94)]],
 'シ': [[(18,16),(28,22),(36,30)], [(12,40),(22,46),(30,54)], [(18,90),(42,78),(66,56),(84,24)]],
 'ス': [[(18,22),(50,20),(76,18,1),(64,44),(44,68),(14,92)], [(52,58),(70,74),(88,90)]],
 'タ': [[(40,8),(32,22),(18,40)], [(34,20),(58,18),(78,16,1),(66,46),(46,72),(16,94)], [(32,44),(50,52),(66,62)]],
 'テ': [[(26,16),(50,15),(74,13)], [(12,40),(50,38),(88,36)], [(52,40),(52,58),(46,76),(30,94)]],
 'ト': [[(34,8),(34,50),(34,94)], [(38,42),(58,50),(76,62)]],
 'ハ': [[(40,26),(30,50),(12,80)], [(60,26),(76,50),(90,78)]],
 'フ': [[(14,24),(50,22),(82,20,1),(72,50),(52,76),(24,94)]],
 'ヘ': [[(8,62),(22,46),(34,32,1),(52,50),(72,66),(92,82)]],
 'ホ': [[(12,34),(50,32),(88,30)], [(50,8),(50,50),(50,88,1),(44,82)],
        [(32,52),(24,68),(12,82)], [(68,52),(78,66),(88,80)]],
 'ユ': [[(20,34),(50,32),(72,30,1),(70,55),(68,74)], [(10,76),(50,74),(90,72)]],
 'ヨ': [[(20,18),(50,17),(76,16,1),(76,50),(76,84)], [(24,50),(50,49),(74,48)], [(18,84),(50,84),(78,84)]],
}
# where the top of the left dakuten mark naturally starts (glyph units)
ANCHOR = {'か':(86,6),'き':(84,8),'く':(76,10),'さ':(86,6),'し':(60,10),'す':(80,4),'て':(76,32),
          'と':(70,10),'は':(86,4),'ふ':(78,12),'へ':(66,16),'カ':(84,6),'キ':(88,8),'シ':(86,2),
          'ス':(84,4),'タ':(84,2),'テ':(84,4),'ト':(58,12),'ハ':(80,4),'フ':(86,0),'ヘ':(66,16),'ホ':(84,6)}
BASE = {'が':'か','ぎ':'き','ぐ':'く','ざ':'さ','じ':'し','ず':'す','で':'て','ど':'と','ば':'は','ぶ':'ふ',
        'べ':'へ','ガ':'カ','ギ':'キ','ジ':'シ','ズ':'ス','ダ':'タ','デ':'テ','ド':'ト','バ':'ハ','ブ':'フ',
        'ベ':'ヘ','ボ':'ホ','ぱ':'は','ぷ':'ふ','パ':'ハ','ポ':'ホ','む':'む','キ':'キ'}
SMALL = {'ゃ':'や','ゅ':'ゆ','ュ':'ユ','ョ':'ヨ'}


def catmull(pts, per=12):
    if len(pts) < 3:
        (x0, y0), (x1, y1) = pts[0], pts[-1]
        return [(x0 + (x1-x0)*t/per, y0 + (y1-y0)*t/per) for t in range(per+1)]
    P = [pts[0]] + pts + [pts[-1]]
    out = []
    for i in range(1, len(P)-2):
        p0, p1, p2, p3 = P[i-1], P[i], P[i+1], P[i+2]
        for k in range(per):
            t = k/per
            out.append(tuple(0.5*((2*p1[j]) + (-p0[j]+p2[j])*t + (2*p0[j]-5*p1[j]+4*p2[j]-p3[j])*t*t
                               + (-p0[j]+3*p1[j]-3*p2[j]+p3[j])*t**3) for j in (0, 1)))
    out.append(pts[-1])
    return out


def smooth(ctrl):
    pieces, cur = [], []
    for p in ctrl:
        cur.append((p[0], p[1]))
        if len(p) > 2 and p[2]:
            pieces.append(cur); cur = [(p[0], p[1])]
    pieces.append(cur)
    out = []
    for pc in pieces:
        if len(pc) < 2: continue
        seg = catmull(pc)
        out += seg if not out else seg[1:]
    return out


def resample(pts, n=None):
    d = [0.0]
    for a, b in zip(pts, pts[1:]):
        d.append(d[-1] + math.dist(a, b))
    L = d[-1]
    if n is None:
        turn = sum(abs(math.atan2(c[1]-b[1], c[0]-b[0]) - math.atan2(b[1]-a[1], b[0]-a[0])) % (2*math.pi)
                   for a, b, c in zip(pts, pts[1:], pts[2:]) if a != b and b != c)
        n = int(max(8, min(40, L/9 + turn*1.5)))
    out, j = [], 0
    for i in range(n):
        s = L*i/(n-1)
        while j < len(d)-2 and d[j+1] < s: j += 1
        seg = d[j+1]-d[j] or 1
        t = (s-d[j])/seg
        out.append((pts[j][0]+(pts[j+1][0]-pts[j][0])*t, pts[j][1]+(pts[j+1][1]-pts[j][1])*t))
    return out


def hand(pts, amp=1.6):
    """Low-frequency wobble plus small per-point noise."""
    L = sum(math.dist(a, b) for a, b in zip(pts, pts[1:]))
    amp *= min(1.0, L/80)
    ph = [rng.uniform(0, 6.3) for _ in range(4)]
    fr = [rng.uniform(1, 3) for _ in range(2)]
    n = len(pts)
    out = []
    for i, (x, y) in enumerate(pts):
        u = i/max(1, n-1)
        out.append([round(x + amp*math.sin(fr[0]*6.28*u+ph[0]) +         rng.gauss(0, .45), 1),
                             round(y + amp*math.sin(fr[1]*6.28*u+ph[1]) + rng.gauss(0, .45), 1)])
    return out


class Frame:
    def __init__(s, ox, oy, sx, sy=None):
        s.ox, s.oy, s.sx, s.sy = ox, oy, sx, sy or sx
    def __call__(s, p):
        return (s.ox + s.sx*p[0], s.oy + s.sy*p[1])


def glyph(ch, fr, perturb=1.6, mods=None):
    strokes = [list(st) for st in G[ch]]
    if mods: strokes = mods(strokes)
    out = []
    for st in strokes:
        shift = (rng.gauss(0, perturb*.7), rng.gauss(0, perturb*.7))
        ctrl = []
        for p in st:
            q = (p[0] + shift[0] + rng.gauss(0, perturb), p[1] + shift[1] + rng.gauss(0, perturb))
            q = fr(q)
            ctrl.append((q[0], q[1], 1) if len(p) > 2 and p[2] else q)
        out.append(smooth(ctrl))
    return out


def mark(x, y, L, ang, bow=None):
    a = math.radians(ang)
    ex, ey = x + L*math.sin(a), y + L*math.cos(a)
    b = rng.uniform(-.12, .12)*L if bow is None else bow*L
    mx, my = (x+ex)/2 + b*math.cos(a), (y+ey)/2 - b*math.sin(a)
    return catmull([(x, y), (mx, my), (ex, ey)], per=6)


def dakuten(ax, ay, L=24, ang=28, gap=17, n=2, dy2=-3):
    out = []
    for i in range(n):
        out.append(mark(ax + i*gap + rng.uniform(-1.5, 1.5), ay + i*dy2 + rng.uniform(-1.5, 1.5),
                        L*rng.uniform(.9, 1.08), ang + rng.uniform(-6, 6)))
    return out


def circle(cx, cy, r=11):
    pts = []
    st = rng.uniform(-170, -130)
    for k in range(26):
        th = math.radians(st + 375*k/25)
        rr = r*(1 + .06*math.sin(3*th + 1))
        pts.append((cx + rr*math.cos(th), cy + rr*.95*math.sin(th)))
    return pts


def rotate(strokes, ang, c=(150, 150)):
    a = math.radians(ang)
    ca, sa = math.cos(a), math.sin(a)
    return [[(c[0] + (x-c[0])*ca - (y-c[1])*sa, c[1] + (x-c[0])*sa + (y-c[1])*ca) for x, y in st] for st in strokes]


def finish(strokes, rot=0.0):
    strokes = rotate(strokes, rot)
    return [hand(resample(st)) for st in strokes]


DRAW = []


def add(id_, target, expect, mistake, note, strokes):
    DRAW.append(dict(id=id_, target=target, expect=expect, mistake=mistake, note=note, strokes=strokes))


def U(a, b): return rng.uniform(a, b)


def single(target, *, s=None, ox=None, oy=None, rot=None, mk=None, mods=None, order=None, rev=(), pre=False):
    """Base character + diacritic. mk(fr, ax, ay) -> list of diacritic strokes (canvas)."""
    s = s or U(2.05, 2.25)
    ox = ox if ox is not None else U(20, 30) - (s-2.15)*25
    oy = oy if oy is not None else U(30, 42)
    fr = Frame(ox, oy, s*U(.95, 1.05), s*U(.95, 1.05))
    b = BASE[target]
    base = glyph(b, fr, mods=mods)
    if order: base = [base[i] for i in order]
    for i in rev: base[i] = base[i][::-1]
    extra = []
    if mk:
        ax, ay = fr(ANCHOR[b])
        extra = mk(fr, ax, ay)
    st = extra + base if pre else base + extra
    return finish(st, U(-3.5, 3.5) if rot is None else rot)


def dk(**kw):
    def f(fr, ax, ay):
        p = dict(L=U(21, 30), ang=U(18, 40), gap=U(14, 22), dx=U(-4, 6), dy=U(-4, 6))
        p.update(kw)
        return dakuten(ax + p['dx'], ay + p['dy'], p['L'], p['ang'], p['gap'], p.get('n', 2))
    return f


def hk(dx=0, dy=0, r=None):
    def f(fr, ax, ay):
        return [circle(ax + 10 + dx + U(-3, 3), ay + 10 + dy + U(-3, 3), r or U(9.5, 13))]
    return f


DAK = ['が','ぎ','ぐ','ざ','じ','ず','で','ど','ば','ぶ','べ','ガ','ギ','ジ','ズ','ダ','デ','ド','バ','ブ','ベ','ボ']
HAN = ['ぱ','ぷ','パ','ポ']
DAK = [c for c in DAK if c != 'ボ'] + ['ボ']

# ---------------- acceptable ----------------
for c in DAK:
    add(f'{c}-ok-1', c, 'acceptable', None, 'Typical proportions with marks at the upper-right shoulder.', single(c, mk=dk()))
extras = [
 ('が', dict(ang=12, L=27), 'Steep, almost vertical marks.'),
 ('ぎ', dict(gap=25), 'Marks a little wider apart than usual.'),
 ('じ', dict(dy=16, dx=4), 'Marks placed slightly lower beside the stroke.'),
 ('ず', dict(gap=11, L=20), 'Short marks written close together.'),
 ('で', dict(dx=8, dy=-6, ang=40), 'Flatter marks set slightly further right.'),
 ('ど', dict(dy=-6, L=28), 'Marks a bit higher and longer.'),
 ('ば', dict(L=17, gap=13), 'Small, neat marks.'),
 ('ガ', dict(ang=44), 'Flat, strongly slanted marks.'),
 ('ジ', dict(dx=-3, dy=2, L=19), 'Small marks tucked close to the third stroke.'),
 ('ダ', dict(dx=8), 'Marks a little further from the shoulder.'),
 ('ド', dict(dx=6, dy=6, gap=20), 'Marks to the right of the vertical, above the dot.'),
 ('ボ', dict(), 'Base tilted clockwise, marks normal.'),
]
for c, kw, note in extras:
    rot = 6 if c == 'ボ' else None
    add(f'{c}-ok-2', c, 'acceptable', None, note, single(c, mk=dk(**kw), rot=rot))
for c in HAN:
    add(f'{c}-ok-1', c, 'acceptable', None, 'Small clockwise circle at the upper right.', single(c, mk=hk()))
    add(f'{c}-ok-2', c, 'acceptable', None, 'Slightly larger circle placed a bit further out.', single(c, mk=hk(dx=4, dy=-3, r=14)))
for c, n in (('む', 2), ('キ', 2)):
    for i in range(n):
        add(f'{c}-ok-{i+1}', c, 'acceptable', None,
            'Natural proportions, slightly wobbly.' if i == 0 else 'Slightly tilted and narrower.',
            single(c, rot=None if i == 0 else -5))

# ---------------- yoon ----------------
YO = {'ぎゃ':('き','ゃ'), 'じゅ':('し','ゅ'), 'ギュ':('キ','ュ'), 'ギョ':('キ','ョ'), 'キュ':('キ','ュ')}


def yoon(t, small_s=None, small_pos=None, main_box=None, order=None, rev=(), mk_kw=None, rot=None, mods=None):
    main, sm = YO[t]
    mx, my, msx, msy = main_box or (U(14, 22), U(28, 36), U(1.7, 1.82), U(2.05, 2.2))
    fr = Frame(mx, my, msx, msy)
    strokes = glyph(main, fr, mods=mods)
    if t[0] in 'ぎじギ':
        ax, ay = fr(ANCHOR[main])
        p = dict(L=U(19, 25), ang=U(20, 38), gap=U(12, 18), dx=U(-3, 3), dy=U(-2, 4))
        p.update(mk_kw or {})
        strokes += dakuten(ax + p['dx'], ay + p['dy'], p['L'], p['ang'], p['gap'], p.get('n', 2))
    ss = small_s or U(.78, .92)
    sx, sy = small_pos or (U(186, 196), U(276, 284) - 100*ss)
    small = glyph(SMALL[sm], Frame(sx, sy, ss), perturb=1.2)
    strokes = strokes + small
    if order: strokes = [strokes[i] for i in order]
    for i in rev: strokes[i] = strokes[i][::-1]
    return finish(strokes, U(-2.5, 2.5) if rot is None else rot)


yo_ok = [('ぎゃ', {}, 'Standard yoon pair, small ya in the lower right.'),
         ('ぎゃ', dict(small_s=.7), 'Rather small ya, still bottom-aligned.'),
         ('じゅ', {}, 'Standard pair.'),
         ('じゅ', dict(small_s=1.0, small_pos=(188, 170)), 'Small yu on the larger side but clearly smaller and low.'),
         ('ギュ', {}, 'Standard pair.'),
         ('ギョ', {}, 'Standard pair.'),
         ('ギョ', dict(small_s=.74, small_pos=(196, 190)), 'Small yo a little higher than the baseline but still lower half.'),
         ('キュ', {}, 'Standard pair.'),
         ('キュ', dict(small_s=.95), 'Slightly bigger small yu.')]
cnt = {}
for t, kw, note in yo_ok:
    cnt[t] = cnt.get(t, 0) + 1
    add(f'{t}-ok-{cnt[t]}', t, 'acceptable', None, note, yoon(t, **kw))

# ---------------- mistakes ----------------
M = []


def mis(t, tag, note, strokes):
    k = sum(1 for d in DRAW if d['target'] == t and d['expect'] == 'mistake') + 1
    add(f'{t}-bad-{k}', t, 'mistake', tag, note, strokes)


def swapped(**kw):
    f = dk(**kw)
    return lambda fr, ax, ay: f(fr, ax, ay)[::-1]


for c in ('が', 'ズ', 'ぶ'):
    mis(c, 'marks_wrong_order', 'Right dakuten mark written before the left one.', single(c, mk=swapped()))


def rev_mark(i):
    f = dk()
    def g(fr, ax, ay):
        m = f(fr, ax, ay); m[i] = m[i][::-1]; return m
    return g


for c, i in (('ぎ', 0), ('デ', 1), ('ば', 1)):
    mis(c, 'mark_reversed', f'The {"left" if i == 0 else "right"} mark is drawn upward from its lower end.', single(c, mk=rev_mark(i)))
mis('ざ', 'marks_before_base', 'Both dakuten marks written first, then the base.', single('ざ', mk=dk(), pre=True))
mis('ド', 'marks_before_base', 'Both dakuten marks written first, then the base.', single('ド', mk=dk(), pre=True))
mis('パ', 'marks_before_base', 'Handakuten circle written before the base.', single('パ', mk=hk(), pre=True))


def far(fx, fy):
    return lambda fr, ax, ay: dakuten(fx, fy, U(22, 27), U(22, 34), U(15, 19))


mis('じ', 'marks_far_away', 'Marks float far to the right, detached from the character.',
    single('じ', s=1.6, ox=30, oy=90, mk=far(240, 50), rot=0))
mis('バ', 'marks_far_away', 'Marks float high in the far upper-right corner.',
    single('バ', s=1.55, ox=25, oy=125, mk=far(245, 15), rot=0))
mis('ぐ', 'marks_far_away', 'Marks far to the right of the small character.',
    single('ぐ', s=1.7, ox=25, oy=70, mk=far(230, 40), rot=0))


def place(px, py, **kw):
    def f(fr, ax, ay):
        x, y = fr((px, py))
        return dakuten(x, y, kw.get('L', U(21, 27)), kw.get('ang', U(22, 34)), kw.get('gap', U(14, 19)))
    return f


mis('で', 'marks_wrong_place', 'Marks written at the upper-left instead of the upper-right.', single('で', mk=place(-6, -14), ox=55))
mis('ブ', 'marks_wrong_place', 'Marks written at the lower right below the stroke end.', single('ブ', mk=place(70, 78), oy=30))
mis('ず', 'marks_wrong_place', 'Marks written at the middle left.', single('ず', mk=place(8, 48), ox=50))
mis('ギ', 'marks_wrong_place', 'Marks written at the lower left.', single('ギ', mk=place(-2, 76), ox=55, oy=30))

mis('ば', 'marks_inside_base', 'Marks drawn across the right vertical and loop.', single('ば', mk=place(50, 22)))
mis('ガ', 'marks_inside_base', 'Marks drawn in the middle of the character over the strokes.', single('ガ', mk=place(44, 38)))
mis('ど', 'marks_inside_base', 'Marks drawn inside the curve over the second stroke.', single('ど', mk=place(48, 42)))

mis('ぶ', 'marks_too_big', 'Marks about half the character height, like extra strokes.', single('ぶ', s=1.7, ox=20, mk=dk(L=95, ang=22, gap=32, dy=10)))
mis('ダ', 'marks_too_big', 'Huge marks as long as the strokes of the base.', single('ダ', s=1.65, ox=20, oy=60, mk=dk(L=90, ang=25, gap=30, dx=-14, dy=-30)))
mis('ジ', 'marks_too_big', 'Long marks reaching half the character height.', single('ジ', s=1.65, ox=20, oy=70, mk=dk(L=85, ang=20, gap=28, dx=-15, dy=-40)))


def joined(kind):
    def f(fr, ax, ay):
        L, a, g = U(22, 27), math.radians(U(22, 32)), U(15, 19)
        p0 = (ax, ay); p1 = (ax + L*math.sin(a), ay + L*math.cos(a))
        p2 = (ax + g, ay - 3); p3 = (p2[0] + L*math.sin(a), p2[1] + L*math.cos(a))
        if kind == 'v':
            pts = catmull([p0, p1], 5) + catmull([p1, p3], 5)[1:]
            pts = catmull([(ax - 2, ay), p1], 5) + catmull([p1, (p2[0] + 6, p2[1])], 5)[1:]
        else:
            pts = catmull([p0, p1], 5) + catmull([p1, p2], 5)[1:] + catmull([p2, p3], 5)[1:]
        return [pts]
    return f


mis('べ', 'marks_joined', 'Marks written as one stroke shaped like a "v".', single('べ', mk=joined('v')))
mis('ボ', 'marks_joined', 'Marks written without lifting the pen (down-up-down zigzag).', single('ボ', mk=joined('w')))
mis('ぎ', 'marks_joined', 'Marks connected into a single zigzag stroke.', single('ぎ', mk=joined('w')))

for c in ('ど', 'ベ', 'ズ'):
    mis(c, 'mark_missing', 'Only one dakuten mark.', single(c, mk=dk(n=1)))
for c in ('が', 'デ', 'ぶ'):
    mis(c, 'extra_mark', 'Three marks instead of two.', single(c, mk=dk(n=3, gap=14, L=22)))
for c in ('ば', 'バ', 'ぶ'):
    mis(c, 'circle_instead_of_marks', 'Handakuten circle instead of dakuten.', single(c, mk=hk()))
for c in ('ぱ', 'ポ', 'ぷ'):
    mis(c, 'marks_instead_of_circle', 'Two dakuten marks instead of the circle.', single(c, mk=dk()))

mis('ぎゃ', 'small_kana_full_size', 'Ya written as big as the main character.',
    yoon('ぎゃ', main_box=(10, 45, 1.3, 1.95), small_s=1.35, small_pos=(150, 55)))
mis('ギョ', 'small_kana_full_size', 'Yo written full height next to the main character.',
    yoon('ギョ', main_box=(10, 45, 1.3, 1.95), small_s=1.3, small_pos=(155, 55)))
mis('キュ', 'small_kana_full_size', 'Yu written full size (as ユ).',
    yoon('キュ', main_box=(10, 45, 1.35, 2.0), small_s=1.35, small_pos=(150, 40)))
mis('じゅ', 'small_kana_raised', 'Small yu placed at the top right.', yoon('じゅ', small_pos=(195, 25), small_s=.8))
mis('ギュ', 'small_kana_raised', 'Small yu placed at the top right.', yoon('ギュ', small_pos=(212, 28), small_s=.68, mk_kw=dict(dx=-14)))
mis('ぎゃ', 'small_kana_raised', 'Small ya placed at the upper right, level with the top.', yoon('ぎゃ', small_pos=(208, 26), small_s=.74, mk_kw=dict(dx=-14)))


def mod_mu_noloop(st):
    st[1] = [(40,8),(40,35),(40,60),(42,74),(48,88),(62,90),(75,84),(80,68)]; return st


def mod_mu_sweep(st):
    st[1] = [(50,8),(50,35),(50,56),(43,65),(36,60),(41,51),(52,57),(52,72),(46,86),(32,90),(20,84),(16,70)]
    st[2] = [(80,34),(86,42),(92,52)]; return st


def mod_ki_vert(st):
    st[2] = [(48,8),(48,50),(48,94)]; return st


def mod_ki_cross(st):
    st[2] = [(76,6),(80,40),(84,70),(88,94)]; return st


def mod_ho_short(st):
    st[1] = [(50,8),(50,28),(50,46,1),(46,42)]; return st


mis('む', 'base_wrong_shape', 'Second stroke has no loop, just a straight line into the bottom curve.', single('む', mods=mod_mu_noloop))
mis('む', 'base_wrong_shape', 'Bottom of the second stroke sweeps to the left instead of right.', single('む', mods=mod_mu_sweep))
mis('キ', 'base_wrong_shape', 'Third stroke is vertical instead of slanting.', single('キ', mods=mod_ki_vert))
mis('キ', 'base_wrong_shape', 'Crossing stroke at the far right end of the bars.', single('キ', mods=mod_ki_cross))
mis('ボ', 'base_wrong_shape', 'Vertical stroke far too short, stops above the two dots.', single('ボ', mods=mod_ho_short, mk=dk()))

mis('キ', 'base_wrong_order', 'Slanted stroke written first, then the two bars.', single('キ', order=[2, 0, 1]))
mis('ギ', 'base_wrong_order', 'Slanted stroke written before the bars.', single('ギ', order=[2, 0, 1], mk=dk()))
mis('む', 'base_wrong_order', 'Looped stroke written before the horizontal bar.', single('む', order=[1, 0, 2]))
mis('ボ', 'base_wrong_order', 'Vertical stroke written before the horizontal bar.', single('ボ', order=[1, 0, 2, 3], mk=dk()))

mis('キ', 'base_reversed', 'First horizontal bar drawn right to left.', single('キ', rev=(0,)))
mis('ジ', 'base_reversed', 'Third stroke drawn top-down instead of sweeping up.', single('ジ', rev=(2,), mk=dk()))
mis('ば', 'base_reversed', 'Horizontal bar drawn right to left.', single('ば', rev=(1,), mk=dk()))
mis('む', 'base_reversed', 'Final dot drawn upward.', single('む', rev=(2,)))

# --------------- output ---------------
for d in DRAW:
    for st in d['strokes']:
        for p in st:
            p[0] = round(min(299, max(0, p[0])), 1); p[1] = round(min(299, max(0, p[1])), 1)
json.dump(DRAW, open(os.path.join(OUT, 'drawings.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=0)

try:
    FONT = ImageFont.truetype('C:/Windows/Fonts/meiryo.ttc', 15)
    NUM = ImageFont.truetype('C:/Windows/Fonts/arial.ttf', 13)
except OSError:
    FONT = NUM = ImageFont.load_default()
COL = [(200,30,30),(30,120,200),(30,160,60),(200,120,0),(140,40,180),(0,150,150),(120,80,40),(220,0,140)]
T, PER, COLS = 240, 30, 6
for page in range(0, len(DRAW), PER):
    items = DRAW[page:page+PER]
    rows = (len(items)+COLS-1)//COLS
    im = Image.new('RGB', (COLS*T, rows*(T+34)), 'white')
    dr = ImageDraw.Draw(im)
    for k, d in enumerate(items):
        x0, y0 = (k % COLS)*T, (k//COLS)*(T+34)
        sc = (T-10)/300
        dr.rectangle([x0+5, y0+5, x0+5+300*sc, y0+5+300*sc], outline=(200,200,200))
        for i, st in enumerate(d['strokes']):
            pts = [(x0+5+p[0]*sc, y0+5+p[1]*sc) for p in st]
            dr.line(pts, fill=COL[i % len(COL)], width=4, joint='curve')
            sx, sy = pts[0]
            dr.ellipse([sx-3, sy-3, sx+3, sy+3], fill=(0,0,0))
            dr.text((sx+3, sy-14), str(i+1), fill=(0,0,0), font=NUM)
        lab = d['id'] + ('' if d['expect'] == 'acceptable' else ' ' + d['mistake'])
        dr.text((x0+5, y0+T-2), lab, fill=(0,0,0) if d['expect'] == 'acceptable' else (190,0,0), font=FONT)
    im.save(os.path.join(OUT, f'preview-{page//PER+1}.png'))
print(len(DRAW))
