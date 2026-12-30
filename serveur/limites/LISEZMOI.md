# D'où viennent les limitations de vitesse

L'appli ne devine rien : elle montre la limitation écrite dans OpenStreetMap, et rien quand elle n'y est pas.

1. GitHub télécharge la France et ses voisins (`pays.txt`), garde les routes dont la limitation est écrite, et les découpe
   en carrés de 55 km (`fabrique.py`). Compter une demi-heure. C'est gratuit : le dépôt est public.
2. Un deuxième programme relit tout (`controle.py`). Si quelque chose a l'air faux, rien n'est remplacé.
3. Le résultat va sur la branche `limites`. Le téléphone y prend le carré où il roule, et le garde deux mois. Ensuite,
   plus besoin de réseau, et personne ne sait où tu es : seulement dans quel carré.

**Pour rafraîchir les données**, deux fois par an environ : change la date écrite en haut de
`.github/workflows/limites.yml`, dans la branche `tableau-de-bord`.

**Pour ajouter un pays** : une ligne dans `pays.txt`.

**Une limitation est fausse ?** Corrige-la sur <https://www.openstreetmap.org> (clé `maxspeed`). Elle arrivera ici à la
fabrication suivante, et servira à tout le monde.
