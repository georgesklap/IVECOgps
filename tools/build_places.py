#!/usr/bin/env python3
"""
places.json: δημόσια/στρατιωτικά νοσοκομεία Αττικής και βάσεις, με θέση και πύλες από OSM (ODbL).
Είσοδος: places.geojsonseq (osmium export: amenity=hospital|clinic|prison, healthcare, landuse...), roads.opl (δρόμοι με συντεταγμένες).
Πύλες = σημεία όπου δρόμος για οχήματα κόβει το όριο του χώρου. Καμία επινοημένη πύλη ή θέση: ό,τι δεν βρεθεί βγαίνει approx=true.
"""
import json, math, re, sys, unicodedata
from build_graph import fields, tags_of

H = [  # όνομα, σύντομο, διεύθυνση, κατά προσέγγιση θέση, λέξεις αναγνώρισης στο OSM
 ("Ευαγγελισμός","Υψηλάντου 45-47, Αθήνα",37.9765,23.7475,"ευαγγελισμος"),
 ("Πολυκλινική Αθηνών","Πειραιώς 3, Αθήνα",37.9842,23.7265,"πολυκλινικη"),
 ("Οφθαλμιατρείο Αθηνών","Ελ. Βενιζέλου 26, Αθήνα",37.9806,23.7335,"οφθαλμιατρειο"),
 ("Ιπποκράτειο","Βασ. Σοφίας 114, Αθήνα",37.9835,23.7580,"ιπποκρατειο"),
 ("Λαϊκό","Αγίου Θωμά 17, Αθήνα",37.9830,23.7665,"λαικο"),
 ("Αλεξάνδρα","Βασ. Σοφίας 80, Αθήνα",37.9819,23.7560,"αλεξανδρα"),
 ("Έλενα Βενιζέλου","Πλ. Έλενας Βενιζέλου 2, Αθήνα",37.9830,23.7540,"ελενα βενιζελου|ελενας βενιζελου"),
 ("Αρεταίειο","Βασ. Σοφίας 76, Αθήνα",37.9808,23.7545,"αρεταιειο"),
 ("Αιγινήτειο","Βασ. Σοφίας 72-74, Αθήνα",37.9800,23.7530,"αιγινητειο"),
 ("Άγιος Σάββας","Λ. Αλεξάνδρας 171, Αθήνα",37.9877,23.7560,"αγιος σαββας"),
 ("Η Ελπίς","Δημητσάνας 7, Αθήνα",37.9885,23.7580,"ελπις"),
 ("Ερυθρός Σταυρός (Κοργιαλένειο-Μπενάκειο)","Αθανασάκη 2, Αθήνα",37.9895,23.7640,"κοργιαλενειο|μπενακειο|ερυθρος σταυρος|ερυθρου σταυρου"),
 ("Σπηλιοπούλειο Αγία Ελένη","Δ. Σούτσου 21, Αθήνα",37.9855,23.7570,"σπηλιοπουλειο|αγια ελενη"),
 ("Παίδων Αγία Σοφία","Θηβών & Παπαδιαμαντοπούλου, Γουδί",37.9851,23.7690,"αγια σοφια|αγ σοφια|νοσοκομειο παιδων"),
 ("Παίδων Αγλαΐα Κυριακού","Θηβών & Λεβαδείας, Γουδί",37.9850,23.7680,"κυριακου"),
 ("Ανδρέας Συγγρός","Ίωνος Δραγούμη 5, Αθήνα",37.9785,23.7560,"συγγρος|συγγρου"),
 ("Γ. Γεννηματάς","Λ. Μεσογείων 154, Αθήνα",37.9960,23.7800,"γεννηματας"),
 ("Σωτηρία","Λ. Μεσογείων 152, Αθήνα",37.9940,23.7850,"σωτηρια"),
 ("ΚΑΤ","Νίκης 2, Κηφισιά",38.0660,23.8060,"κατ"),
 ("Σισμανόγλειο","Σισμανογλείου 1, Μαρούσι",38.0440,23.8180,"σισμανογλειο"),
 ("Αμαλία Φλέμιγκ","25ης Μαρτίου 14, Μελίσσια",38.0480,23.8330,"φλεμιγκ|φλεμινγκ"),
 ("Παίδων Πεντέλης","Ιπποκράτους 8, Παλαιά Πεντέλη",38.0500,23.8650,"παιδων πεντελης|πεντελης"),
 ("Άγιοι Ανάργυροι","Καλυφτάκη 145, Κηφισιά",38.0950,23.8000,"αγιοι αναργυροι"),
 ("ΕΚΑ (Κέντρο Αποκατάστασης)","Σπ. Θεολόγου 1 & Λ. Φυλής, Ίλιον",38.0430,23.6960,"αποκαταστασης"),
 ("Αγία Όλγα (Κωνσταντοπούλειο)","Αγίας Όλγας 3-5, Νέα Ιωνία",38.0370,23.7540,"αγια ολγα|κωνσταντοπουλειο"),
 ("Παμμακάριστος","Ιακωβάτων 43, Κάτω Πατήσια",38.0230,23.7270,"παμμακαριστος"),
 ("Αττικόν","Ρίμινι 1, Χαϊδάρι",38.0150,23.6680,"αττικον"),
 ("Δαφνί (Ψυχιατρικό Αττικής)","Λεωφόρος Αθηνών 374, Χαϊδάρι",38.0130,23.6390,"ψυχιατρικο νοσοκομειο αττικης|ψυχιατρικο νοσοκομειο αθηνων|δαφνι|δαφνιου|ψνα"),
 ("Δρομοκαΐτειο","Ιερά Οδός 343, Χαϊδάρι",38.0120,23.6500,"δρομοκαιτειο"),
 ("Νίκαιας (Άγιος Παντελεήμων)","Ανδρέα Π. Μαντούβαλου 3, Νίκαια",37.9720,23.6480,"νικαιας|αγιος παντελεημων"),
 ("Λοιμωδών (Αγία Βαρβάρα)","Δωδεκανήσου 1, Αγία Βαρβάρα",37.9890,23.6600,"αγια βαρβαρα|αγιας βαρβαρας|λοιμωδων"),
 ("Τζάνειο","Ζαννή & Αφεντούλη 1, Πειραιάς",37.9420,23.6480,"τζανειο"),
 ("Μεταξά","Μπόταση 51, Πειραιάς",37.9380,23.6450,"μεταξα"),
 ("Ασκληπιείο Βούλας","Βασ. Παύλου 1, Βούλα",37.8460,23.7640,"ασκληπιειο"),
 ("Θριάσιο","Λ. Γ. Γεννηματά, Μαγούλα",38.0750,23.5350,"θριασιο"),
 ("Ωνάσειο","Λ. Συγγρού 356, Καλλιθέα",37.9490,23.6980,"ωνασειο"),
 ("401 Στρατιωτικό","Λ. Μεσογείων 138, Αθήνα",37.9920,23.7790,"401"),
 ("251 Αεροπορίας","Λ. Π. Κανελλοπούλου 3, Αθήνα",37.9915,23.7830,"251"),
 ("417 ΝΙΜΤΣ","Μονής Πετράκη 10-12, Αθήνα",37.9790,23.7500,"νιμτς|417"),
 ("Ναυτικό Νοσοκομείο Αθηνών","Δεινοκράτους 70, Αθήνα",37.9800,23.7495,"ναυτικο"),
]
B = [("Φυλακές Κορυδαλλού","Σολωμού 3-5, Κορυδαλλός","σολωμου"),("Γυναικείες φυλακές","Σολωμού 2-4, Κορυδαλλός","σολωμου"),
     ("Νοσοκομείο Κρατουμένων","Νικηφορίδη 2, Κορυδαλλός","νικηφοριδη")]

# Επιλογές του χρήστη (24/12/2026): μόνο αυτοί οι δρόμοι φαίνονται ως είσοδος.
ONLY = {"Ευαγγελισμός": "μαρασλη", "Ιπποκράτειο": "πυρρη", "Λαϊκό": "αγιου θωμα", "Παίδων Αγία Σοφία": "θηβων", "Γ. Γεννηματάς": "μεσογειων",
        "Σωτηρία": "μεσογειων", "ΚΑΤ": "νικησ", "Αττικόν": "ριμινι"}
# Χωρίς πύλη στον χάρτη: είσοδος από τη διεύθυνση (λέξη αναζήτησης δρόμου, κείμενο που φαίνεται).
STREET = {"Παίδων Αγλαΐα Κυριακού": ("θηβων", "Θηβών"), "Δαφνί (Ψυχιατρικό Αττικής)": ("αθηνων", "Λ. Καβάλας (Αθηνών)"), "Λοιμωδών (Αγία Βαρβάρα)": ("δωδεκανησου", "Δωδεκανήσου"),
          "Δρομοκαΐτειο": ("ιερα οδοσ", "Ιερά Οδός"), "Ωνάσειο": ("συγγρου", "Λ. Συγγρού"), "Πολυκλινική Αθηνών": ("πειραιωσ|τσαλδαρη", "Πειραιώς"),
          "Οφθαλμιατρείο Αθηνών": ("πανεπιστημιου|ελευθεριου βενιζελου|ελ βενιζελου", "Πανεπιστημίου"), "Αλεξάνδρα": ("σοφιασ", "Βασ. Σοφίας"), "Αιγινήτειο": ("σοφιασ", "Βασ. Σοφίας"),
          "Σπηλιοπούλειο Αγία Ελένη": ("σουτσου", "Δ. Σούτσου")}

def norm(s):
    s = unicodedata.normalize('NFD', s.lower())
    return re.sub(r'\s+', ' ', ''.join(c for c in s if not unicodedata.combining(c)).replace('ς', 'σ'))
def dist(a, b): return math.hypot((a[0]-b[0])*111195, (a[1]-b[1])*111195*math.cos(math.radians(a[0])))
def has(name, keys):
    n = ' ' + re.sub(r'[^\w]+', ' ', norm(name)) + ' '
    return any((' ' + norm(k) + ' ') in n for k in keys.split('|'))
def rings(g):
    c = g['coordinates']
    if g['type'] == 'Polygon': r = [c[0]]
    elif g['type'] == 'MultiPolygon': r = [p[0] for p in c]
    else: return []
    return [[(y, x) for x, y in q] for q in r]
def centre(f):
    r = rings(f['geometry'])
    if not r: x, y = f['geometry']['coordinates']; return (y, x)
    big = max(r, key=len); return (sum(p[0] for p in big)/len(big), sum(p[1] for p in big)/len(big))
def area(f):
    a = 0
    for r in rings(f['geometry']):
        k = math.cos(math.radians(r[0][0]))
        a += abs(sum((r[i][1]*r[i+1][0]-r[i+1][1]*r[i][0]) for i in range(len(r)-1)))/2*k*111195**2
    return a
def cross(p, q, a, b):
    d = (q[0]-p[0])*(b[1]-a[1])-(q[1]-p[1])*(b[0]-a[0])
    if d == 0: return None
    t = ((a[0]-p[0])*(b[1]-a[1])-(a[1]-p[1])*(b[0]-a[0]))/d; u = ((a[0]-p[0])*(q[1]-p[1])-(a[1]-p[1])*(q[0]-p[0]))/d
    return (p[0]+t*(q[0]-p[0]), p[1]+t*(q[1]-p[1])) if 0 <= t <= 1 and 0 <= u <= 1 else None

def inside(p, r):
    c = False
    for (a1, o1), (a2, o2) in zip(r, r[1:]):
        if (a1 > p[0]) != (a2 > p[0]) and p[1] < (o2 - o1) * (p[0] - a1) / (a2 - a1) + o1: c = not c
    return c

def way_dir(t):
    v = t.get('oneway')
    if v in ('yes', '1', 'true'): return 1
    if v in ('-1', 'reverse'): return -1
    return 1 if t.get('junction') in ('roundabout', 'circular') and v != 'no' else 0

def gates(rs, ways):
    """(είσοδοι [(σημείο, 'in'|'both')], μόνο έξοδοι [σημείο]) από τη φορά του δρόμου στο σημείο που κόβει το όριο."""
    ins = []; outs = []
    for r in rs:
        bb = (min(p[0] for p in r)-1e-4, max(p[0] for p in r)+1e-4, min(p[1] for p in r)-1e-4, max(p[1] for p in r)+1e-4)
        for t, p in ways:
            if t.get('access') == 'no' or t.get('motor_vehicle') == 'no': continue
            if not any(bb[0] <= q[0] <= bb[1] and bb[2] <= q[1] <= bb[3] for q in p): continue
            xs = []                              # (απόσταση κατά μήκος, σημείο, προς τα μέσα κατά τη φορά σχεδίασης)
            acc = 0
            for i in range(len(p)-1):
                L = dist(p[i], p[i+1])
                hit = [x for x in (cross(p[i], p[i+1], r[j], r[j+1]) for j in range(len(r)-1)) if x]
                for x in sorted(hit, key=lambda x: dist(p[i], x)):
                    k = min(1.0, 0.5 / max(L, 0.5)); q = (x[0]+(p[i+1][0]-p[i][0])*k, x[1]+(p[i+1][1]-p[i][1])*k)
                    if xs and acc + dist(p[i], x) - xs[-1][0] < 0.3: continue
                    xs.append((acc + dist(p[i], x), x, inside(q, r)))
                acc += L
            for n, (d, x, inward) in enumerate(xs):
                # δρόμος που απλώς γλείφει τη γωνία του ορίου (μέσα λιγότερο από 20 μ.) δεν είναι πύλη
                other = xs[n+1][0] if inward and n+1 < len(xs) else xs[n-1][0] if not inward and n > 0 else None
                if other is not None and abs(other - d) < 20: continue
                w = way_dir(t)
                if w == 0: ins.append((x, 'both'))
                elif (w == 1) == inward: ins.append((x, 'in'))
                else: outs.append(x)
    ins.sort(key=lambda z: z[1] != 'in')
    ki = []
    for x, k in ins:
        if all(dist(x, y) > 30 for y, _ in ki): ki.append((x, k))
    ko = []
    for x in outs:
        if all(dist(x, y) > 30 for y in ko): ko.append(x)
    return ki, ko

def street(x, named):
    best = min(((min(dist(x, (a[0]+(b[0]-a[0])*k/8, a[1]+(b[1]-a[1])*k/8)) for a, b in zip(p, p[1:]) for k in range(9)), t) for n, t, p in named
                if n and any(abs(q[0]-x[0]) < 0.004 and abs(q[1]-x[1]) < 0.004 for q in p)), key=lambda z: z[0], default=None)
    return (best[1].get('name:el') or best[1].get('name')) if best and best[0] < 150 else ''

def on_street(c, keys, named, maxd):
    """Το κοντινότερο σημείο του δρόμου στο νοσοκομείο: (απόσταση, σημείο, όνομα δρόμου)."""
    best = None
    for n, t, p in named:
        if not any(k in n for k in keys.split('|')) or not any(abs(q[0]-c[0]) < 0.04 and abs(q[1]-c[1]) < 0.04 for q in p): continue
        for a, b in zip(p, p[1:]):
            for k in range(11):
                q = (a[0]+(b[0]-a[0])*k/10, a[1]+(b[1]-a[1])*k/10); d = dist(q, c)
                if d <= maxd and (best is None or d < best[0]): best = (d, q, n)
    return best

def main(seq, opl, out):
    feats = []
    for line in open(seq, encoding='utf-8'):
        line = line.strip('\x1e\n ')
        if line:
            f = json.loads(line)
            if f['geometry']['type'] in ('Point', 'Polygon', 'MultiPolygon'): feats.append(f)
    ways = []
    for line in open(opl, encoding='utf-8'):
        if line[0] != 'w': continue
        d = fields(line); t = tags_of(d.get('T', ''))
        if t.get('highway') in ('footway','path','steps','cycleway','pedestrian','corridor','construction','proposed','track','bridleway','platform','elevator',None): continue
        pts = [(float(m.group(2)), float(m.group(1))) for m in re.finditer(r'n-?\d+x(-?[\d.]+)y(-?[\d.]+)', d.get('N', ''))]
        if len(pts) > 1: ways.append((t, pts))
    named = [(norm(t.get('name:el') or t.get('name') or ''), t, p) for t, p in ways]
    fname = lambda f: ' '.join(str(f['properties'].get(k, '')) for k in ('name', 'name:el', 'official_name', 'alt_name', 'short_name', 'old_name'))
    hos = [f for f in feats if f['properties'].get('amenity') in ('hospital', 'clinic') or f['properties'].get('healthcare') in ('hospital', 'clinic')]
    res = []; bad = []
    for name, addr, la, lo, keys in H:
        c = [f for f in hos if has(fname(f), keys) and dist(centre(f), (la, lo)) < (250 if name == 'Παίδων Αγία Σοφία' else 3500)]
        # προτίμηση: amenity=hospital και η μεγαλύτερη έκταση (ο χώρος, όχι ένα κτίριο)
        c.sort(key=lambda f: (f['properties'].get('amenity') != 'hospital', -area(f), dist(centre(f), (la, lo))))
        o = {'name': name, 'addr': addr, 'kind': 'hospital', 'lat': la, 'lon': lo, 'approx': not c, 'gates': []}
        if c:
            f = c[0]; ce = centre(f); o['lat'], o['lon'] = round(ce[0], 6), round(ce[1], 6)
            ins, outs = gates(rings(f['geometry']), ways)
            if name in ONLY: ins = [z for z in ins if ONLY[name] in norm(street(z[0], named))]; assert ins, name + ': χάθηκε η επιλεγμένη είσοδος'
            for x, kind in ins[:14]:
                o['gates'].append({'lat': round(x[0], 6), 'lon': round(x[1], 6), 'street': street(x, named), 'both': kind == 'both'})
            print(f"ΠΥΛΕΣ|{name}|{len(o['gates'])}")
            for x, kind in ins: print(f"  ΕΙΣΟΔΟΣ|{kind}|{street(x, named)}|{x[0]:.6f},{x[1]:.6f}")
            for x in outs: print(f"  ΕΞΟΔΟΣ||{street(x, named)}|{x[0]:.6f},{x[1]:.6f}")
            print(f"OK  {name}: «{f['properties'].get('name')}» {o['lat']},{o['lon']} πύλες {len(o['gates'])} από προσέγγιση {dist(ce,(la,lo)):.0f} μ.")
        else: bad.append(name); print('??  ' + name + ': δεν βρέθηκε στο OSM. Κοντινά:')
        if not c:
            for d, f in sorted(((dist(centre(f), (la, lo)), f) for f in feats if dist(centre(f), (la, lo)) < 1800), key=lambda z: z[0])[:12]: print(f"??     {d:.0f} μ. «{fname(f).strip()}» {f['properties'].get('amenity')} {centre(f)}")
        if name in STREET and not o['gates']:
            keys, label = STREET[name]; q = on_street((o['lat'], o['lon']), keys, named, 2500 if o['approx'] else 500)
            assert q or o['approx'], name + ': δεν βρέθηκε ο δρόμος ' + label
            if q: o['gates'].append({'lat': round(q[1][0], 6), 'lon': round(q[1][1], 6), 'street': label, 'addr': True})
            print(f"ΑΠΟ ΔΙΕΥΘΥΝΣΗ|{name}|{label}|{q and (round(q[0]), q[1], q[2])}")
        assert o['gates'] or o['approx'], name + ': χωρίς είσοδο'
        res.append(o)
    pr = [(norm(fname(f)), centre(f)) for f in feats if f['properties'].get('amenity') == 'prison' and dist(centre(f), (37.982, 23.647)) < 1500]
    for name, addr, st in B:
        fem = name.startswith('Γυναικείες')
        mine = [c for n, c in pr if ('γυναικ' in n) == fem] or [c for _, c in pr]
        ref = mine[0] if mine else (37.982, 23.647)
        c = [(dist(q, ref), q) for n, t, p in named if n.endswith(norm(st)) for a, b in zip(p, p[1:]) for q in [((a[0]+b[0])/2, (a[1]+b[1])/2)]]
        c = [x for x in c if x[0] < 1200]
        q = min(c)[1] if c else ref
        if not c: bad.append(name)
        res.append({'name': name, 'addr': addr, 'kind': 'base', 'lat': round(q[0], 6), 'lon': round(q[1], 6), 'approx': not c, 'gates': []})
        print(('OK  ' if c else '??  ') + f'{name}: {q}')
    json.dump(res, open(out, 'w', encoding='utf-8'), ensure_ascii=False, indent=0)
    print(f'{len(res)} μέρη, κατά προσέγγιση: {bad}')
if __name__ == '__main__': main(*sys.argv[1:4])
