#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright (C) 2026 the "Tableau de bord moto" contributors.
"""Relit tous les fichiers de limitations, sans rien reprendre du programme qui les a écrits, et refuse le lot s'il a l'air faux.

usage : controle.py DOSSIER [petit]      petit : un seul petit pays, pour un essai ; on ne regarde pas les quantités
"""
import collections
import gzip
import math
import os
import re
import struct
import sys


def main():
    dossier, petit = sys.argv[1], sys.argv[2:] == ["petit"]
    km, routes, total, plus_gros = collections.Counter(), 0, 0, 0
    noms = sorted(f for f in os.listdir(dossier) if f.endswith(".bin.gz"))
    for nom in noms:
        m = re.fullmatch(r"9_(\d+)_(\d+)\.bin\.gz", nom)
        assert m and int(m[1]) < 512 and int(m[2]) < 512, nom
        ferme = open(os.path.join(dossier, nom), "rb").read()
        b = gzip.decompress(ferme)
        total += len(ferme)
        plus_gros = max(plus_gros, len(ferme))
        assert len(ferme) < 2_000_000 and len(b) < 8_000_000, f"{nom} : trop gros pour l'appli"
        assert b[:4] == b"MLV1" and 20260101 <= struct.unpack_from("<I", b, 4)[0] <= 20991231, nom
        ou = struct.unpack_from("<1025I", b, 8)
        assert ou[0] == 0 and all(p <= q for p, q in zip(ou, ou[1:])) and 4108 + ou[-1] == len(b), nom
        for i in range(1024):
            p, fin = 4108 + ou[i], 4108 + ou[i + 1]
            ty = int(m[2]) * 32 + i // 32
            metres = 40075016.686 / 2 ** 14 / 1024 / math.cosh(math.pi * (1 - 2 * (ty + 0.5) / 2 ** 14))   # dans un pas

            def nombre():
                nonlocal p
                r = d = 0
                while True:
                    assert p < fin, nom
                    c = b[p]
                    p += 1
                    r |= (c & 127) << d
                    d += 7
                    if c < 128:
                        return r

            def signe():
                n = nombre()
                return -(n + 1) // 2 if n % 2 else n // 2

            while p < fin:
                aller, retour, p = b[p] * 5, b[p + 1] * 5, p + 2
                assert max(aller, retour) >= 10 and max(aller, retour) <= 130, (nom, aller, retour)
                n = nombre()
                assert 2 <= n <= 20000, (nom, n)
                x, y = signe(), signe()
                long = 0.0
                for _ in range(n - 1):
                    dx, dy = signe(), signe()
                    long += math.hypot(dx, dy)
                    x += dx
                    y += dy
                assert -60000 < x < 60000 and -60000 < y < 60000, (nom, x, y)
                routes += 1
                km[aller or retour] += long * metres / 1000
    print(f"{len(noms)} carrés, {routes} morceaux de route, {total / 1e6:.1f} Mo, le plus gros {plus_gros / 1e3:.0f} Ko")
    print("km par limitation : " + ", ".join(f"{k} : {v:,.0f}" for k, v in sorted(km.items())))
    if petit:
        return
    # La France seule : 626 000 bouts de route à 50, 574 000 à 30, 203 000 à 80, 83 000 à 90, 21 000 à 130 (décembre 2026).
    assert 200 <= len(noms) <= 600, "nombre de carrés"
    assert routes >= 1_200_000, "il manque des routes"
    assert 8e6 <= total <= 90e6, "poids"
    for limite, au_moins in ((30, 20_000), (50, 30_000), (70, 6_000), (80, 25_000), (90, 8_000), (110, 3_000), (130, 4_000)):
        assert km[limite] >= au_moins, f"trop peu de routes à {limite} : {km[limite]:.0f} km"


if __name__ == "__main__":
    main()
    print("Tout est bon.")
