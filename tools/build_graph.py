#!/usr/bin/env python3
"""
Γράφος δρόμων Αττικής για την ΚΛΟΥΒΑ GPS (βάση: MotoGPS), από OSM (ODbL, © OpenStreetMap contributors).
Είσοδος: OPL με συντεταγμένες στους κόμβους των δρόμων (osmium add-locations-to-ways).
Έξοδος: δυαδικό αρχείο MGR1 (little endian) και .sha256.

Μορφή MGR1:
  b"MGR1", i32 version, i64 builtMs, i32 N, i32 E, i32 S, i32 R, i32 NAMES
  N x (i32 latE6, i32 lonE6)      κόμβοι γράφου
  N x u8 flags                     bit0 φανάρι
  (N+1) x i32 firstOut             CSR
  E x edge (28 bytes): i32 from, i32 to, i32 shapeStart, i32 shapeCount, i32 lenCm,
                       u8 cls, u8 maxspeed, u8 lanes, u8 flags, i32 nameIdx
       flags: bit0 μονόδρομος, bit1 φανάρι στο τέλος, bit2 κυκλικός κόμβος, bit3 link, bit4 διόδια (build-40)
  Προαιρετικό τέλος (build-40, παλαιότεροι αναγνώστες το αγνοούν):
  b"LAN1", i32 L, L x (i32 edge, u16 len, utf8)   λωρίδες στροφών (OSM turn:lanes) της ακμής, προς την κατεύθυνσή της
  b"VEH1", i32 V, V x (i32 edge, u16 ύψος cm, u16 πλάτος cm, u16 βάρος 0,1 τ, u16 μήκος cm, u16 οδόστρωμα cm, u8 σημαίες)
       σημαίες: 1 hgv=no, 2 χωρίς παρκαρισμένα, 4 παρκαρισμένα, 8 στεγασμένο πέρασμα άγνωστου ύψους, 16 φραγμένο (κολωνάκια)
  S x (i32 latE6, i32 lonE6)       σχήματα ακμών (μαζί με αρχή και τέλος)
  R x (i32 inEdge, i32 outEdge)    απαγορευμένες στροφές
  NAMES x (u16 len, utf8)
"""
import hashlib, math, re, struct, sys, time

CLS = {  # κατηγορία -> (κωδικός, προεπιλεγμένο όριο km/h)
    'motorway': (1, 120), 'trunk': (2, 90), 'primary': (3, 70), 'secondary': (4, 60),
    'tertiary': (5, 50), 'unclassified': (6, 40), 'residential': (7, 30),
    'living_street': (8, 20), 'service': (9, 20),
    'motorway_link': (1, 80), 'trunk_link': (2, 60), 'primary_link': (3, 50),
    'secondary_link': (4, 50), 'tertiary_link': (5, 40),
}
DENY = {'no', 'private', 'agricultural', 'forestry', 'delivery', 'customers', 'emergency'}

ESC = re.compile(r'%([0-9a-fA-F]+)%')
def unesc(s): return ESC.sub(lambda m: chr(int(m.group(1), 16)), s)

def tags_of(field):
    t = {}
    if not field: return t
    for kv in field.split(','):
        if '=' in kv:
            k, v = kv.split('=', 1)
            t[unesc(k)] = unesc(v)
    return t

def fields(line):
    d = {}
    for f in line.rstrip('\n').split(' '):
        if f: d[f[0]] = f[1:]
    return d

def routable(t):
    hw = t.get('highway')
    if hw not in CLS: return False
    if hw == 'service' and t.get('service') in ('parking_aisle', 'driveway', 'drive-through', 'emergency_access'):
        return False
    if t.get('area') == 'yes': return False
    if (t.get('motor_vehicle') or t.get('vehicle') or t.get('access')) in DENY: return False
    return True

def oneway(t):
    o = t.get('oneway')
    if o in ('yes', '1', 'true'): return 1
    if o == '-1' or o == 'reverse': return -1
    if o in ('no', '0', 'false'): return 0
    if t.get('junction') in ('roundabout', 'circular'): return 1
    if t.get('highway') in ('motorway', 'motorway_link'): return 1
    return 0

def maxspeed(t, default):
    v = t.get('maxspeed', '')
    m = re.match(r'^\s*(\d+)', v)
    if m:
        s = int(m.group(1))
        if 'mph' in v: s = int(s * 1.609)
        if 5 <= s <= 150: return s
    if v.endswith(':urban'): return 50
    return default

LANE_OK = re.compile(r'^(none|through|left|right|slight_left|slight_right|sharp_left|sharp_right|reverse|merge_to_left|merge_to_right)?$')

def clean_lanes(v):
    """turn:lanes «left|left;through|» → κανονικοποιημένο· None αν δεν είναι έγκυρο (δεν μαντεύουμε)."""
    if not v: return None
    out = []
    for lane in v.split('|'):
        vals = [x.strip() for x in lane.split(';')]
        if not all(LANE_OK.match(x) for x in vals): return None
        out.append(';'.join(x if x else 'none' for x in vals))
    return '|'.join(out) if 1 <= len(out) <= 12 else None

def turn_lanes(t, ow):
    """(προς τα εμπρός, προς τα πίσω) για τις ακμές του δρόμου· turn:lanes χωρίς :forward ισχύει μόνο σε μονόδρομο."""
    f = clean_lanes(t.get('turn:lanes:forward')) or (clean_lanes(t.get('turn:lanes')) if ow == 1 else None)
    b = clean_lanes(t.get('turn:lanes:backward')) or (clean_lanes(t.get('turn:lanes')) if ow == -1 else None)
    return f, b

def lanes(t):
    try: return max(1, min(8, int(str(t.get('lanes', '0')).split(';')[0])))
    except ValueError: return 0

def metres(v):
    """«3.5», «3,5 m», «11'6"» → εκατοστά, 0 αν άγνωστο."""
    if not v: return 0
    v = v.strip().replace(',', '.')
    m = re.match(r"^(\d+)'\s*(\d+)?", v)
    if m: return round((int(m.group(1)) * 12 + int(m.group(2) or 0)) * 2.54)
    m = re.match(r'^(\d+(?:\.\d+)?)\s*(m|meters?|cm)?$', v)
    if not m: return 0
    x = float(m.group(1)); x = x if m.group(2) == 'cm' else x * 100
    return round(x) if 50 <= x <= 6000 else 0

def tonnes(v):
    if not v: return 0
    m = re.match(r'^(\d+(?:[.,]\d+)?)\s*(t|kg)?$', v.strip())
    if not m: return 0
    x = float(m.group(1).replace(',', '.')); x = x / 1000 if m.group(2) == 'kg' or x > 200 else x
    return round(x * 10) if 0.5 <= x <= 100 else 0

BLOCK = {'bollard', 'block', 'jersey_barrier', 'cycle_barrier', 'chain', 'log', 'debris', 'planter'}
def vehicle(t):
    """(ύψος, πλάτος, βάρος, μήκος, οδόστρωμα, σημαίες)"""
    h = metres(t.get('maxheight') or t.get('maxheight:physical'))
    w = metres(t.get('maxwidth:physical') or t.get('maxwidth'))
    ton = tonnes(t.get('maxweight') or t.get('maxweightrating'))
    l = metres(t.get('maxlength'))
    road = metres(t.get('width:carriageway') or t.get('width'))
    b = 0
    if t.get('hgv') == 'no' or t.get('goods') == 'no': b |= 1
    pk = [t.get(k) for k in ('parking:both', 'parking:left', 'parking:right', 'parking:lane:both', 'parking:lane:left', 'parking:lane:right')]
    pk = [x for x in pk if x]
    no = ('no', 'no_parking', 'no_stopping', 'separate', 'off_street')
    if pk and all(x in no for x in pk) and (t.get('parking:both') or t.get('parking:lane:both') or len(pk) >= 2): b |= 2
    elif any(x not in no for x in pk): b |= 4
    if not h and (t.get('tunnel') == 'building_passage' or t.get('covered') in ('yes', 'arcade')): b |= 8
    if t.get('barrier') in BLOCK and (t.get('motor_vehicle') or t.get('access')) not in ('yes',): b |= 16
    return (h, w, ton, l, min(road, 60000), b)

def merge(a, b):
    m = lambda x, y: min(x, y) if x and y else x or y
    return (m(a[0], b[0]), m(a[1], b[1]), m(a[2], b[2]), m(a[3], b[3]), a[4], a[5] | b[5])

def hav(a, b):
    la1, lo1, la2, lo2 = map(math.radians, (a[0], a[1], b[0], b[1]))
    h = math.sin((la2 - la1) / 2) ** 2 + math.cos(la1) * math.cos(la2) * math.sin((lo2 - lo1) / 2) ** 2
    return 2 * 6371008.8 * math.asin(min(1, math.sqrt(h)))

def build(opl_path, out_path):
    signals = set()
    node_veh = {}
    ways = []
    rels = []
    with open(opl_path, encoding='utf-8') as f:
        for line in f:
            c = line[0]
            if c == 'n':
                d = fields(line)
                t = tags_of(d.get('T', ''))
                nv = vehicle(t); nv = (nv[0], nv[1], nv[2], nv[3], 0, nv[5] & 16)
                if any(nv): node_veh[int(d['n'])] = nv
                if t.get('highway') == 'traffic_signals' or t.get('crossing') == 'traffic_signals':
                    signals.add(int(d['n']))
            elif c == 'w':
                d = fields(line)
                t = tags_of(d.get('T', ''))
                if not routable(t): continue
                nodes = []
                for nd in d.get('N', '').split(','):
                    m = re.match(r'n(-?\d+)x(-?[\d.]+)y(-?[\d.]+)', nd)
                    if m: nodes.append((int(m.group(1)), float(m.group(3)), float(m.group(2))))
                if len(nodes) >= 2: ways.append((int(d['w']), t, nodes))
            elif c == 'r':
                d = fields(line)
                t = tags_of(d.get('T', ''))
                if t.get('type') != 'restriction': continue
                r = t.get('restriction')
                if not r: continue
                frm = via = to = None
                for m in d.get('M', '').split(','):
                    mm = re.match(r'([nwr])(-?\d+)@(.*)', m)
                    if not mm: continue
                    typ, mid, role = mm.group(1), int(mm.group(2)), mm.group(3)
                    if role == 'from' and typ == 'w': frm = mid
                    elif role == 'to' and typ == 'w': to = mid
                    elif role == 'via' and typ == 'n': via = mid
                if frm and via and to: rels.append((r, frm, via, to))

    use = {}
    for _, _, nodes in ways:
        for i, (nid, _, _) in enumerate(nodes):
            use[nid] = use.get(nid, 0) + (2 if i in (0, len(nodes) - 1) else 1)
    gid = {}
    coords = []
    def g(n):
        if n[0] not in gid:
            gid[n[0]] = len(coords); coords.append((n[1], n[2], 1 if n[0] in signals else 0))
        return gid[n[0]]

    names = {'': 0}; name_list = ['']
    edges = []   # [from, to, shape(list), lenM, cls, maxspd, lanes, flags, nameIdx, wayId, turnLanes]
    for wid, t, nodes in ways:
        hw = t['highway']
        cls, dflt = CLS[hw]
        ms = maxspeed(t, dflt); ln = lanes(t); ow = oneway(t)
        rb = t.get('junction') in ('roundabout', 'circular')
        link = hw.endswith('_link')
        toll = (t.get('toll') or '') == 'yes'
        wv = vehicle(t)
        tl_f, tl_b = turn_lanes(t, ow)
        nm = t.get('name:el') or t.get('name') or t.get('ref') or ''
        if nm not in names: names[nm] = len(name_list); name_list.append(nm)
        ni = names[nm]
        start = 0
        for i in range(1, len(nodes)):
            nid = nodes[i][0]
            if i == len(nodes) - 1 or use.get(nid, 0) >= 2 or nid in signals or nid in node_veh:
                seg = nodes[start:i + 1]
                L = sum(hav((seg[k][1], seg[k][2]), (seg[k + 1][1], seg[k + 1][2])) for k in range(len(seg) - 1))
                a, b = g(seg[0]), g(seg[-1])
                base = (1 if ow != 0 else 0) | (4 if rb else 0) | (8 if link else 0) | (16 if toll else 0)
                pts = [(p[1], p[2]) for p in seg]
                v = wv
                # Εμπόδιο σε κόμβο: το κομμάτι πριν από αυτό δεν οδηγεί πουθενά για την κλούβα (και στις δύο φορές)
                for q in (seg[0][0], seg[-1][0]):
                    if q in node_veh: v = merge(v, node_veh[q])
                # Οι λωρίδες του OSM ισχύουν στο ΤΕΛΟΣ του δρόμου (στη διασταύρωση όπου κόβεται)· όχι σε ενδιάμεσες διασταυρώσεις
                if ow >= 0:
                    edges.append([a, b, pts, L, cls, ms, ln, base | (2 if seg[-1][0] in signals else 0), ni, wid, tl_f if i == len(nodes) - 1 else None, v])
                if ow <= 0:
                    edges.append([b, a, pts[::-1], L, cls, ms, ln, base | (2 if seg[0][0] in signals else 0), ni, wid, tl_b if start == 0 else None, v])
                start = i

    edges.sort(key=lambda e: e[0])
    N = len(coords); E = len(edges)
    first = [0] * (N + 1)
    for e in edges: first[e[0] + 1] += 1
    for i in range(N): first[i + 1] += first[i]

    # Απαγορευμένες στροφές
    inc = {}; out = {}
    for idx, e in enumerate(edges):
        inc.setdefault(e[1], []).append(idx); out.setdefault(e[0], []).append(idx)
    banned = set()
    for r, frm, via, to in rels:
        v = gid.get(via)
        if v is None: continue
        ins = [i for i in inc.get(v, []) if edges[i][9] == frm]
        outs = out.get(v, [])
        for i in ins:
            if r.startswith('no_'):
                for o in outs:
                    if edges[o][9] == to: banned.add((i, o))
            elif r.startswith('only_'):
                for o in outs:
                    if edges[o][9] != to: banned.add((i, o))
    banned = sorted(banned)

    S = sum(len(e[2]) for e in edges)
    buf = bytearray()
    buf += b'MGR1' + struct.pack('<iqiiiii', 1, int(time.time() * 1000), N, E, S, len(banned), len(name_list))
    for la, lo, _ in coords: buf += struct.pack('<ii', round(la * 1e6), round(lo * 1e6))
    buf += bytes(c[2] for c in coords)
    buf += struct.pack('<%di' % (N + 1), *first)
    sp = 0
    for e in edges:
        buf += struct.pack('<iiiiiBBBBi', e[0], e[1], sp, len(e[2]), round(e[3] * 100), e[4], e[5], e[6], e[7], e[8])
        sp += len(e[2])
    for e in edges:
        for la, lo in e[2]: buf += struct.pack('<ii', round(la * 1e6), round(lo * 1e6))
    for a, b in banned: buf += struct.pack('<ii', a, b)
    for nm in name_list:
        bb = nm.encode('utf-8')[:65535]
        buf += struct.pack('<H', len(bb)) + bb
    # build-40: λωρίδες στροφών (μόνο όπου τις έχει καταγράψει το OSM — ποτέ επινοημένες)
    lan = [(i, e[10]) for i, e in enumerate(edges) if e[10]]
    buf += b'LAN1' + struct.pack('<i', len(lan))
    for i, v in lan:
        bb = v.encode('utf-8')[:65535]
        buf += struct.pack('<iH', i, len(bb)) + bb
    vv = [(i, e[11]) for i, e in enumerate(edges) if any(e[11])]
    buf += b'VEH1' + struct.pack('<i', len(vv))
    for i, v in vv: buf += struct.pack('<iHHHHHB', i, *v)
    print('περιορισμοί: ύψος %d, πλάτος %d, βάρος %d, μήκος %d, γνωστό οδόστρωμα %d, hgv=no %d, στοές %d, φραγμένα %d (ακμές)' % (
        *[sum(1 for _, v in vv if v[k]) for k in range(5)], *[sum(1 for _, v in vv if v[5] & b) for b in (1, 8, 16)]))
    print('ΧΑΜΗΛΑ ΥΨΗ < 3,40 μ.:', sorted({(name_list[edges[i][8]] or '(χωρίς όνομα)', v[0] / 100, round(edges[i][2][0][0], 4), round(edges[i][2][0][1], 4)) for i, v in vv if v[0] and v[0] < 340}))
    with open(out_path, 'wb') as f: f.write(buf)
    h = hashlib.sha256(buf).hexdigest()
    with open(out_path + '.sha256', 'w') as f: f.write(h)
    print(f'κόμβοι {N}, ακμές {E}, σημεία σχήματος {S}, απαγορεύσεις {len(banned)}, ονόματα {len(name_list)}, '
          f'διόδια {sum(1 for e in edges if e[7] & 16)} ακμές, λωρίδες {len(lan)} ακμές, '
          f'μέγεθος {len(buf)/1e6:.1f} MB, sha256 {h}')

if __name__ == '__main__':
    build(sys.argv[1], sys.argv[2])
    if len(sys.argv) > 3 and sys.argv[3] == '--check':
        with open(sys.argv[2], 'rb') as f: hdr = f.read(40)
        n, e = struct.unpack('<ii', hdr[16:24])
        if e < 10000: sys.exit(f'Ο γράφος είναι άδειος ή ελλιπής ({e} ακμές)')
