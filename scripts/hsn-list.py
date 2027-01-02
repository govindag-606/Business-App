#!/usr/bin/env python3
"""Makes src/main/resources/hsn-sac.tsv from the official list of HSN and SAC codes.
Download it from https://tutorial.gst.gov.in/downloads/HSN_SAC.xlsx (GST portal), then:
  python3 -I scripts/hsn-list.py HSN_SAC.xlsx "1 Jan 2027"     (the date the file was last changed)"""
import re, sys, zipfile
from pathlib import Path
from xml.etree import ElementTree

NS = '{http://schemas.openxmlformats.org/spreadsheetml/2006/main}'
OUT = Path(__file__).resolve().parents[1] / 'src/main/resources/hsn-sac.tsv'


def sheets(path):
    with zipfile.ZipFile(path) as z:
        if sum(i.file_size for i in z.infolist()) > 60_000_000: sys.exit('This file is too large to be the HSN list.')
        shared = [''.join(t.text or '' for t in s.iter(NS + 't')) for s in ElementTree.fromstring(z.read('xl/sharedStrings.xml'))]
        for name in sorted(n for n in z.namelist() if re.fullmatch(r'xl/worksheets/sheet\d+\.xml', n)):
            for row in ElementTree.fromstring(z.read(name)).iter(NS + 'row'):
                cells = []
                for c in row.iter(NS + 'c'):
                    v = c.find(NS + 'v')
                    cells.append('' if v is None else shared[int(v.text)] if c.get('t') == 's' else v.text)
                yield cells


def text_of(raw):
    """Some rows hold the whole path, 'FISH AND ...~Fish, dried~Other:': the last part is the one of the code."""
    parts = [re.sub(r'\s+', ' ', p.replace('_x000D_', ' ').replace('EASAM', 'ESAM').replace('easam', 'esam')).strip(' :;.-') for p in raw.split('~')]
    text = next((p for p in reversed(parts) if p), '')
    return text if re.search('[a-z]', text) else text.capitalize()


codes = {}
for cells in sheets(sys.argv[1]):
    code = re.sub(r'\s', '', cells[0]) if cells else ''
    if not code.isdigit(): continue
    code = code if len(code) % 2 == 0 else '0' + code      # the spreadsheet dropped the first 0
    if len(code) in (4, 6, 8) and len(cells) > 1: codes.setdefault(code, text_of(cells[1]))
# The file has rows that are no codes: '-' (no longer in use), 909101 (0909 10 1x with digits cut off), 3056 (0305 6), 1111 'AKASH test'.
parents = {c[:4] for c in codes if len(c) > 4}
# 8021 'Almonds' is the group 0802 1: 'In shell' below it says nothing without that word.
for group, name in [('0' + c, t) for c, t in codes.items() if len(c) == 4 and c not in parents and t and t != 'Other']:
    for c in codes:
        if len(c) > 4 and c.startswith(group) and name.lower() not in codes[c].lower(): codes[c] = f'{name}: {codes[c]}'
codes = {c: t for c, t in codes.items() if t and (len(c) != 6 or c[:4] in codes) and (len(c) != 4 or c in parents)}
if len(codes) < 20000 or codes.get('1006', '').lower() != 'rice': sys.exit(f'Only {len(codes)} codes read: is this the right file?')
OUT.write_text(f'# HSN and SAC codes, GST portal, HSN_SAC.xlsx of {sys.argv[2]}; no GST rates\n' + ''.join(f'{c}\t{codes[c]}\n' for c in sorted(codes)), encoding='utf-8')
print(len(codes), 'codes,', OUT.stat().st_size // 1024, 'KB')
