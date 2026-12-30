#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright (C) 2026 the "Tableau de bord moto" contributors.
"""Fabrique les limitations de vitesse de Motiq à partir d'extraits d'OpenStreetMap.

usage : fabrique.py SORTIE DATE extrait.osm.pbf [extrait2.osm.pbf ...]
        DATE : jour des données, AAAAMMJJ

Un fichier par carré de zoom 9 (55 km de côté en France), nommé 9_x_y.bin.gz. Une fois ouvert :
  0     « MLV1 »
  4     la date, sur 4 octets, petit bout d'abord comme tous les nombres d'ici
  8     1 025 positions sur 4 octets : où commence chacune des 32 x 32 tuiles de zoom 14, et où finit la dernière
  4108  les routes de chaque tuile, à la suite. Une route :
          1 octet   limitation dans le sens du tracé, divisée par 5 ; 0 : pas connue
          1 octet   limitation dans l'autre sens
          nombre de points, puis x et y du premier, puis les écarts, en pas de 4 unités.
          (4 096 unités par tuile, soit 1,7 m par pas en France. Nombres à longueur variable ; écarts en zigzag.)

Seules les routes dont la limitation est écrite dans OpenStreetMap y sont. Rien n'est deviné.
"""
import gzip
import math
import os
import re
import struct
import sys
import time

import osmium

TUILE = 4096            # unités dans une tuile de zoom 14
MONDE = 2 ** 14 * TUILE
PAS = 4                 # unités dans un pas
MARGE = 48              # une route qui passe à 20 m d'une tuile compte aussi pour elle
FIN = 2.5               # le tracé simplifié s'écarte d'un mètre au plus

ROUTES = {
    "motorway", "motorway_link", "trunk", "trunk_link", "primary", "primary_link", "secondary", "secondary_link",
    "tertiary", "tertiary_link", "unclassified", "residential", "living_street", "service", "road", "busway",
}
# Les limitations écrites en toutes lettres : « FR:urban » veut dire « celle des villes de France ».
MOTS = {
    "FR:urban": 50, "FR:rural": 80, "FR:motorway": 130, "FR:living_street": 20, "FR:zone_de_rencontre": 20,
    "MC:urban": 50,
    "CH:urban": 50, "CH:rural": 80, "CH:trunk": 100, "CH:motorway": 120, "CH:living_street": 20,
    "BE:urban": 50, "BE-WAL:urban": 50, "BE-VLG:urban": 50, "BE-BRU:urban": 30, "BE-WAL:rural": 90, "BE-VLG:rural": 70,
    "BE:motorway": 120, "BE:trunk": 120, "BE:living_street": 20,
    "LU:urban": 50, "LU:rural": 90, "LU:motorway": 130, "LU:living_street": 20,
}
ZONE = re.compile(r"[A-Z]{2}(?:-[A-Z]{2,3})?:(?:zone:?)?(\d{2})")


def lire(texte):
    """La limitation en km/h, ou 0 si ce texte n'en donne pas une seule, sûre."""
    t = texte.strip()
    if t in MOTS:
        return MOTS[t]
    m = re.fullmatch(r"(\d{1,3})(?: ?km/?h)?", t) or ZONE.fullmatch(t)
    n = int(m.group(1)) if m else 0
    return n if 10 <= n <= 130 and n % 5 == 0 else 0


def limites(t):
    """(dans le sens du tracé, dans l'autre sens)"""
    n = 0
    # Ce qui est écrit pour les motos passe avant. Une limitation variable n'est pas remplacée par celle du pays.
    for cle in ("maxspeed:motorcycle", "maxspeed", "maxspeed:type", "source:maxspeed", "zone:maxspeed", "zone:traffic"):
        if cle in t:
            n = lire(t[cle])
            if n or cle.startswith("maxspeed") and cle != "maxspeed:type":
                break
    else:
        if t.get("highway") == "living_street":
            n = 20
    aller = lire(t["maxspeed:forward"]) if "maxspeed:forward" in t else n
    retour = lire(t["maxspeed:backward"]) if "maxspeed:backward" in t else n
    return aller, retour


def monde(lat, lon):
    s = math.sin(math.radians(lat))
    return (lon + 180) / 360 * MONDE, (0.5 - math.log((1 + s) / (1 - s)) / (4 * math.pi)) * MONDE


def simplifie(p):
    """Douglas-Peucker, sans récursion."""
    n = len(p)
    if n < 3:
        return p
    garde = bytearray(n)
    garde[0] = garde[-1] = 1
    pile = [(0, n - 1)]
    while pile:
        a, b = pile.pop()
        if b - a < 2:
            continue
        ax, ay = p[a]
        dx, dy = p[b][0] - ax, p[b][1] - ay
        l2 = dx * dx + dy * dy
        loin, ou = FIN * FIN, 0
        for i in range(a + 1, b):
            x, y = p[i][0] - ax, p[i][1] - ay
            u = max(0.0, min(1.0, (x * dx + y * dy) / l2)) if l2 else 0.0
            d = (x - u * dx) ** 2 + (y - u * dy) ** 2
            if d > loin:
                loin, ou = d, i
        if ou:
            garde[ou] = 1
            pile += [(a, ou), (ou, b)]
    return [q for q, g in zip(p, garde) if g]


def nombre(o, n):
    while n > 127:
        o.append(n & 127 | 128)
        n >>= 7
    o.append(n)


def signe(o, n):
    nombre(o, n * 2 if n >= 0 else -n * 2 - 1)


class Carres:
    def __init__(self):
        self.c = {}
        self.nb = 0

    def pose(self, tx, ty, aller, retour, p):
        """Un morceau de route, dans la tuile tx, ty."""
        o = self.c.setdefault((tx >> 5, ty >> 5), {}).setdefault((ty & 31) * 32 + (tx & 31), bytearray())
        x0, y0 = tx * TUILE, ty * TUILE
        q = [(round((x - x0) / PAS), round((y - y0) / PAS)) for x, y in p]
        q = [a for i, a in enumerate(q) if not i or a != q[i - 1]]
        if len(q) < 2:
            return
        o += bytes((aller // 5, retour // 5))
        nombre(o, len(q))
        signe(o, q[0][0])
        signe(o, q[0][1])
        for a, b in zip(q, q[1:]):
            signe(o, b[0] - a[0])
            signe(o, b[1] - a[1])
        self.nb += 1

    def route(self, aller, retour, p):
        p = simplifie(p)
        xs, ys = [q[0] for q in p], [q[1] for q in p]
        a, b = int((min(xs) - MARGE) // TUILE), int((max(xs) + MARGE) // TUILE)
        c, d = int((min(ys) - MARGE) // TUILE), int((max(ys) + MARGE) // TUILE)
        if a == b and c == d:
            self.pose(a, c, aller, retour, p)
            return
        # À cheval sur plusieurs tuiles : chacune reçoit les morceaux qui passent chez elle.
        ou = {}
        for i in range(len(p) - 1):
            (x, y), (z, t) = p[i], p[i + 1]
            for tx in range(int((min(x, z) - MARGE) // TUILE), int((max(x, z) + MARGE) // TUILE) + 1):
                for ty in range(int((min(y, t) - MARGE) // TUILE), int((max(y, t) + MARGE) // TUILE) + 1):
                    if touche(tx, ty, x, y, z, t):
                        ou.setdefault((tx, ty), []).append(i)
        for (tx, ty), l in ou.items():
            deb = 0
            for j in range(1, len(l) + 1):
                if j == len(l) or l[j] != l[j - 1] + 1:
                    self.pose(tx, ty, aller, retour, p[l[deb]:l[j - 1] + 2])
                    deb = j

    def ecrit(self, dossier, date):
        os.makedirs(dossier, exist_ok=True)
        total = 0
        for (x, y), t in sorted(self.c.items()):
            ou, suite, n = [], [], 0
            for i in range(1024):
                ou.append(n)
                if i in t:
                    suite.append(bytes(t[i]))
                    n += len(t[i])
            ou.append(n)
            b = b"MLV1" + struct.pack("<I", date) + struct.pack("<1025I", *ou) + b"".join(suite)
            z = gzip.compress(b, 9, mtime=0)
            with open(os.path.join(dossier, f"9_{x}_{y}.bin.gz"), "wb") as f:
                f.write(z)
            total += len(z)
        return total


def touche(tx, ty, x, y, z, t):
    """Ce segment passe-t-il dans la tuile, marge comprise ? (Liang-Barsky)"""
    a, b = 0.0, 1.0
    for o, d, bas in ((x, z - x, tx * TUILE - MARGE), (y, t - y, ty * TUILE - MARGE)):
        haut = bas + TUILE + 2 * MARGE
        if d == 0:
            if not bas <= o <= haut:
                return False
            continue
        u, v = (bas - o) / d, (haut - o) / d
        if u > v:
            u, v = v, u
        a, b = max(a, u), min(b, v)
        if a > b:
            return False
    return True


def main():
    sortie, date, entrees = sys.argv[1], int(sys.argv[2]), sys.argv[3:]
    debut, carres, vues, km, par = time.time(), Carres(), 0, 0.0, {}
    deja = set()   # une route de frontière est dans les deux pays : une fois suffit
    for f in entrees:
        lues = osmium.FileProcessor(f).with_locations().with_filter(osmium.filter.KeyFilter("highway"))
        for o in lues:
            if not o.is_way() or o.id in deja:
                continue
            t = {e.k: e.v for e in o.tags}
            if t.get("highway") not in ROUTES or t.get("area") == "yes":
                continue
            aller, retour = limites(t)
            if not aller and not retour:
                continue
            ll = [(n.location.lat, n.location.lon) for n in o.nodes if n.location.valid()]
            if len(ll) < 2:
                continue
            deja.add(o.id)
            p = [monde(*q) for q in ll]
            m = 40075016.686 / MONDE * math.cos(math.radians(ll[0][0]))
            long = sum(math.hypot(b[0] - a[0], b[1] - a[1]) for a, b in zip(p, p[1:])) * m / 1000
            vues += 1
            km += long
            par[aller or retour] = par.get(aller or retour, 0) + long
            carres.route(aller, retour, p)
        print(f"{os.path.basename(f)} : {vues} routes, {km:,.0f} km, {time.time() - debut:.0f} s", flush=True)
    total = carres.ecrit(sortie, date)
    gros = max(os.path.getsize(os.path.join(sortie, f)) for f in os.listdir(sortie)) if carres.c else 0
    print(f"{len(carres.c)} carrés, {carres.nb} morceaux, {total / 1e6:.1f} Mo, le plus gros {gros / 1e3:.0f} Ko, {time.time() - debut:.0f} s")
    print("km par limitation : " + ", ".join(f"{k} : {v:,.0f}" for k, v in sorted(par.items())))


if __name__ == "__main__":
    main()
