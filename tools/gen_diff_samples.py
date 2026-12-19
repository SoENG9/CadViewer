#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""v1.8.0：生成图纸对比演示用的改版前 / 改版后 DXF 示例。

v1: 外框 4 条线 + 4 个孔 + 2 条文字
v2: 删 1 个孔、加 1 个中心孔、加 1 条对角线、改写 1 条文字
用于「文件 → 对比 → 内置改版示例」一键看到绿/红/琥珀差异高亮。
"""
import os

BASE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(BASE, 'app', 'src', 'main', 'assets')
SAMPLES = os.path.join(BASE, 'samples')


def header():
    return [
        '0', 'SECTION', '2', 'HEADER',
        '9', '$ACADVER', '1', 'AC1015',
        '9', '$INSUNITS', '70', '4',
        '0', 'ENDSEC',
        '0', 'SECTION', '2', 'ENTITIES',
    ]


def line(layer, x0, y0, x1, y1):
    return ['0', 'LINE', '8', layer,
            '10', str(x0), '20', str(y0), '30', '0.0',
            '11', str(x1), '21', str(y1), '31', '0.0']


def circle(layer, cx, cy, r):
    return ['0', 'CIRCLE', '8', layer,
            '10', str(cx), '20', str(cy), '30', '0.0', '40', str(r)]


def text(layer, x, y, s, h=5.0):
    return ['0', 'TEXT', '8', layer,
            '10', str(x), '20', str(y), '30', '0.0',
            '40', str(h), '1', s]


def build(rows):
    out = header()
    for r in rows:
        out.extend(r)
    out.extend(['0', 'ENDSEC', '0', 'EOF'])
    return '\n'.join(out) + '\n'


def main():
    frame = [
        line('OUTLINE', 0, 0, 120, 0),
        line('OUTLINE', 120, 0, 120, 80),
        line('OUTLINE', 120, 80, 0, 80),
        line('OUTLINE', 0, 80, 0, 0),
    ]
    holes_v1 = [
        circle('HOLES', 20, 20, 8),
        circle('HOLES', 100, 20, 8),
        circle('HOLES', 20, 60, 8),
        circle('HOLES', 100, 60, 8),   # v2 删除这个孔
    ]
    notes_v1 = [
        text('NOTE', 8, 92, 'PLATE 120x80'),
        text('NOTE', 8, 86, '4-D16 THRU'),   # v2 改成 3-D16 THRU
    ]

    v1 = build(frame + holes_v1 + notes_v1)
    v2 = build(frame + holes_v1[:3] + [
        circle('HOLES', 60, 40, 14),        # 新增中心大孔
        line('CENTER', 0, 0, 120, 80),      # 新增对角线
    ] + [notes_v1[0], text('NOTE', 8, 86, '3-D16 THRU')])

    for d in (ASSETS, SAMPLES):
        os.makedirs(d, exist_ok=True)
        for name, data in (('35_diff_v1.dxf', v1), ('36_diff_v2.dxf', v2)):
            with open(os.path.join(d, name), 'w', encoding='ascii', newline='\n') as f:
                f.write(data)
            print('wrote', os.path.join(d, name), len(data), 'bytes')


if __name__ == '__main__':
    main()
