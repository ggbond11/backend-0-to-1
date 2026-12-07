#!/usr/bin/env python3
"""Render the W7 article cover and lookup diagram with PIL.

Output: cover.png (1200x510), lookup.png (1200x1600).
Run: python3 render.py
"""
from PIL import Image, ImageDraw, ImageFont, ImageFilter

FONT = "/System/Library/AssetsV2/com_apple_MobileAsset_Font8/86ba2c91f017a3749571a82f2c6d890ac7ffb2fb.asset/AssetData/PingFang.ttc"
SC_REGULAR, SC_MEDIUM, SC_SEMIBOLD = 3, 7, 11
MONO = "/System/Library/Fonts/Menlo.ttc"
S = 2  # supersample factor


def font(size, index=SC_REGULAR, mono=False):
    return ImageFont.truetype(MONO if mono else FONT, size * S, index=0 if mono else index)


def canvas(w, h, top, bottom):
    img = Image.new("RGB", (w * S, h * S), top)
    d = ImageDraw.Draw(img)
    for y in range(h * S):
        t = y / (h * S - 1)
        color = tuple(int(top[i] + (bottom[i] - top[i]) * t) for i in range(3))
        d.line([(0, y), (w * S, y)], fill=color)
    return img, d


def text(d, xy, s, f, fill, anchor="la"):
    d.text((xy[0] * S, xy[1] * S), s, font=f, fill=fill, anchor=anchor)


def rrect(d, box, r, fill=None, outline=None, width=1):
    d.rounded_rectangle([v * S for v in box], radius=r * S, fill=fill,
                        outline=outline, width=width * S)


def line(d, pts, fill, width=2):
    d.line([(x * S, y * S) for x, y in pts], fill=fill, width=width * S)


def cover():
    W, H = 1200, 510
    img, d = canvas(W, H, (7, 11, 20), (13, 21, 38))

    # subtle grid
    for x in range(0, W, 40):
        line(d, [(x, 0), (x, H)], (255, 255, 255), 1)
    for y in range(0, H, 40):
        line(d, [(0, y), (W, y)], (255, 255, 255), 1)
    # dim the grid by overlaying the gradient again
    overlay = Image.new("RGBA", img.size, (0, 0, 0, 0))
    od = ImageDraw.Draw(overlay)
    for y in range(H * S):
        t = y / (H * S - 1)
        color = (int(7 + 6 * t), int(11 + 10 * t), int(20 + 18 * t), 225)
        od.line([(0, y), (W * S, y)], fill=color)
    img = Image.alpha_composite(img.convert("RGBA"), overlay).convert("RGB")
    d = ImageDraw.Draw(img)

    # glows
    glow = Image.new("RGB", img.size, (0, 0, 0))
    gd = ImageDraw.Draw(glow)
    gd.ellipse([1700 * S, -420 * S, 2600 * S, 480 * S], fill=(20, 70, 110))
    glow = glow.filter(ImageFilter.GaussianBlur(120 * S))
    img = Image.blend(img, glow, 0.35)
    d = ImageDraw.Draw(img)

    # left content
    rrect(d, (64, 44, 250, 82), 19, fill=(8, 30, 48), outline=(30, 90, 130), width=1)
    d.ellipse([80 * S, 60 * S, 88 * S, 68 * S], fill=(34, 197, 94))
    text(d, (98, 55), "W7 · MySQL 索引实验", font(15, SC_MEDIUM), (125, 211, 252))

    text(d, (62, 104), "索引为什么是", font(66, SC_SEMIBOLD), (232, 238, 252))
    text(d, (62, 184), "B+ 树", font(74, SC_SEMIBOLD), (56, 189, 248))

    text(d, (64, 296), "我在 100 万行数据上跑了 12 组实验", font(25, SC_REGULAR), (159, 176, 204))

    def metric(x, label, num, color):
        rrect(d, (x, 362, x + 282, 450), 14, fill=(15, 24, 42), outline=(38, 52, 78), width=1)
        text(d, (x + 20, 377), label, font(14, SC_MEDIUM), (143, 163, 196))
        fnum = font(27, SC_SEMIBOLD, mono=True)
        text(d, (x + 20, 402), num, fnum, color)
        w = d.textlength(num, font=fnum) / S
        text(d, (x + 20 + w, 402), " 行", font(27, SC_SEMIBOLD), color)

    metric(64, "无索引 · 全表扫描", "1,048,576", (252, 165, 165))
    text(d, (370, 392), "→", font(34, SC_REGULAR), (100, 116, 139))
    metric(430, "有索引 · 只读", "19", (74, 222, 128))

    # tree on the right
    tx = 764
    rrect(d, (tx + 96, 142, tx + 258, 188), 10, fill=(17, 28, 51), outline=(56, 189, 248), width=2)
    text(d, (tx + 177, 165), "[100|500|900]", font(15, SC_MEDIUM, mono=True), (125, 211, 252), "mm")

    mids = [(tx + 8, "[10|40|70]"), (tx + 146, "[120|150]"), (tx + 284, "[220|260]")]
    for mx, label in mids:
        rrect(d, (mx, 238, mx + 100, 280), 9, fill=(17, 28, 51), outline=(43, 74, 122), width=1)
        text(d, (mx + 50, 259), label, font(13, SC_REGULAR, mono=True), (191, 219, 254), "mm")
    for mx in (tx + 58, tx + 196, tx + 334):
        line(d, [(tx + 177, 188), (mx, 238)], (43, 74, 122), 2)

    leaves = [(tx + 2, "id 1–80"), (tx + 140, "id 81–160"), (tx + 278, "id 161–240")]
    for lx, label in leaves:
        rrect(d, (lx, 330, lx + 108, 374), 8, fill=(13, 36, 32), outline=(31, 111, 74), width=1)
        text(d, (lx + 54, 352), label, font(12, SC_REGULAR, mono=True), (134, 239, 172), "mm")
    for mx in (tx + 58, tx + 196, tx + 334):
        line(d, [(mx, 280), (mx, 330)], (31, 111, 74), 2)

    text(d, (tx + 196, 396), "3 层 · 叶子链表 · 16KB 页", font(13, SC_REGULAR), (100, 116, 139), "mm")
    text(d, (1136, 470), "573ms → 0.01ms", font(14, SC_MEDIUM, mono=True), (100, 116, 139), "ra")

    img = img.resize((W, H), Image.LANCZOS)
    img.save("cover.png", optimize=True)
    print("cover.png", img.size)


def lookup():
    W, H = 1200, 1600
    img, d = canvas(W, H, (247, 249, 252), (238, 242, 248))

    # header
    rrect(d, (64, 54, 288, 92), 19, fill=(224, 242, 254), outline=None)
    text(d, (80, 64), "W7 · MySQL 索引", font(16, SC_MEDIUM), (2, 132, 199))
    text(d, (62, 112), "一次回表，发生了什么？", font(48, SC_SEMIBOLD), (15, 23, 42))
    text(d, (64, 180), "二级索引拿到主键，再回聚簇索引取整行", font(22, SC_REGULAR), (71, 85, 105))

    # SQL pill
    rrect(d, (64, 226, 1136, 292), 14, fill=(15, 23, 42))
    text(d, (88, 245), "SELECT * FROM posts WHERE author_id = 12345;", font(21, SC_REGULAR, mono=True), (125, 211, 252))

    # step 1
    text(d, (64, 330), "① 二级索引 B+ 树", font(27, SC_SEMIBOLD), (2, 132, 199))
    text(d, (360, 338), "idx_posts_author_created (author_id, created_at)", font(17, SC_REGULAR, mono=True), (100, 116, 139))
    rrect(d, (64, 372, 1136, 640), 18, fill=(255, 255, 255), outline=(219, 227, 238), width=2)

    rrect(d, (414, 398, 786, 448), 10, fill=(239, 246, 255), outline=(147, 197, 253), width=2)
    text(d, (600, 423), "(12345, created_at)", font(17, SC_MEDIUM, mono=True), (30, 64, 175), "mm")
    leaf_data = [
        ("(12345, 03-01)", "id=900"),
        ("(12345, 03-02)", "id=1200"),
        ("(12345, 03-05)", "id=1500"),
    ]
    for i, (k, v) in enumerate(leaf_data):
        lx = 120 + i * 320
        line(d, [(600, 448), (lx + 130, 500)], (147, 197, 253), 2)
        rrect(d, (lx, 500, lx + 264, 584), 12, fill=(240, 253, 244), outline=(74, 222, 128), width=2)
        text(d, (lx + 132, 522), k, font(14, SC_REGULAR, mono=True), (22, 101, 52), "mm")
        text(d, (lx + 132, 554), "→ " + v, font(18, SC_SEMIBOLD, mono=True), (21, 128, 61), "mm")
    text(d, (600, 612), "叶子只存「索引列 + 主键」，不存整行", font(16, SC_REGULAR), (100, 116, 139), "mm")

    # arrow 1
    line(d, [(600, 654), (600, 706)], (148, 163, 184), 3)
    d.polygon([(594 * S, 700 * S), (606 * S, 700 * S), (600 * S, 712 * S)], fill=(148, 163, 184))
    text(d, (620, 668), "拿到 19 个主键：900, 1200, 1500 …", font(17, SC_MEDIUM), (71, 85, 105))

    # step 2
    text(d, (64, 738), "② 聚簇索引 B+ 树", font(27, SC_SEMIBOLD), (194, 65, 12))
    fsub = font(17, SC_REGULAR, mono=True)
    text(d, (338, 746), "PRIMARY (id) ·", fsub, (100, 116, 139))
    wsub = d.textlength("PRIMARY (id) ·", font=fsub) / S
    text(d, (338 + wsub + 8, 746), "叶子就是整行数据", font(17, SC_REGULAR), (100, 116, 139))
    rrect(d, (64, 780, 1136, 1032), 18, fill=(255, 255, 255), outline=(219, 227, 238), width=2)
    rrect(d, (414, 806, 786, 856), 10, fill=(255, 247, 237), outline=(253, 186, 116), width=2)
    text(d, (600, 831), "PRIMARY (id)", font(17, SC_MEDIUM, mono=True), (154, 52, 18), "mm")
    rows = [("id=900", "[ title, content, status … ]"), ("id=1200", "[ title, content, status … ]"), ("id=1500", "[ title, content, status … ]")]
    for i, (k, v) in enumerate(rows):
        lx = 100 + i * 344
        line(d, [(600, 856), (lx + 150, 906)], (253, 186, 116), 2)
        rrect(d, (lx, 906, lx + 300, 982), 12, fill=(255, 251, 235), outline=(251, 191, 36), width=2)
        text(d, (lx + 150, 928), k, font(17, SC_SEMIBOLD, mono=True), (146, 64, 14), "mm")
        text(d, (lx + 150, 958), v, font(12, SC_REGULAR, mono=True), (120, 53, 15), "mm")
    text(d, (600, 1008), "每拿到一个主键，就做一次主键 B+ 树查找（随机 IO）", font(16, SC_REGULAR), (100, 116, 139), "mm")

    # arrow 2
    line(d, [(600, 1046), (600, 1094)], (148, 163, 184), 3)
    d.polygon([(594 * S, 1088 * S), (606 * S, 1088 * S), (600 * S, 1100 * S)], fill=(148, 163, 184))
    text(d, (620, 1058), "19 次查找，取回 19 行完整数据", font(17, SC_MEDIUM), (71, 85, 105))

    # result
    rrect(d, (64, 1122, 1136, 1214), 16, fill=(240, 253, 244), outline=(74, 222, 128), width=2)
    text(d, (96, 1146), "③ 查询结果", font(26, SC_SEMIBOLD), (21, 128, 61))
    text(d, (320, 1149), "19 行完整数据，查询结束", font(22, SC_REGULAR), (22, 101, 52))

    # callout
    rrect(d, (64, 1252, 1136, 1482), 18, fill=(15, 23, 42))
    text(d, (96, 1280), "记住三件事", font(22, SC_SEMIBOLD), (125, 211, 252))
    notes = [
        ("回表", "= 二级索引拿到主键后，再查一次聚簇索引"),
        ("2 万行结果", "= 2 万次随机主键查找，不是 2 万行顺序读"),
        ("覆盖索引", "= 查询列都在二级索引里，可以免掉第 ② 步"),
    ]
    for i, (k, v) in enumerate(notes):
        y = 1330 + i * 48
        d.ellipse([98 * S, (y + 8) * S, 108 * S, (y + 18) * S], fill=(56, 189, 248))
        text(d, (124, y), k, font(18, SC_MEDIUM), (226, 232, 240))
        text(d, (124 + 18 * len(k) + 22, y), v, font(18, SC_REGULAR), (148, 163, 184))

    text(d, (600, 1540), "索引省的不是字节，是页。", font(20, SC_MEDIUM), (100, 116, 139), "ma")

    img = img.resize((W, H), Image.LANCZOS)
    img.save("lookup.png", optimize=True)
    print("lookup.png", img.size)


if __name__ == "__main__":
    cover()
    lookup()
