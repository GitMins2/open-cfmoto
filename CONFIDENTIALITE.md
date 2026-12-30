# Motiq : confidentialité et autorisations

_Dernière mise à jour : 30 décembre 2026. Projet à relire avant toute diffusion._

Motiq est une version modifiée d'OpenCfMoto (licence AGPL v3). Elle n'est ni l'appli d'origine, ni
soutenue par ses auteurs.

**En bref :** pas de compte, pas de publicité, pas de statistiques envoyées. Tes trajets, ton
kilométrage et ton entretien restent sur ton téléphone. L'appli contacte des services de cartes
pour dessiner la carte autour de toi, chercher une adresse ou calculer un itinéraire, et un service
météo pour afficher la température.

## Ce qui reste sur ton téléphone

| Données | Détail | Comment les effacer |
| --- | --- | --- |
| Trajets | Points GPS, distance, durée, vitesse, date | Trajets ▸ un trajet ▸ Supprimer |
| Entretien et essence | Kilométrage, pleins et leur prix, entretiens et leur prix, dates, tâches, photo de la moto | Réglages ▸ Tout réinitialiser |
| Moto enregistrée | Nom et mot de passe Wi-Fi de la moto, contenu du QR code | Réglages ▸ Tout réinitialiser |
| Partage de connexion | Nom et mot de passe du partage de connexion, si tu les saisis | Désinstaller l'appli |
| Journal technique | Messages de diagnostic, partagés seulement si tu touches « Partager » | Désinstaller l'appli |

Les mots de passe Wi-Fi sont enregistrés sans chiffrement dans l'espace privé de l'appli. Ils ne font
pas partie de la sauvegarde Google. Le reste (trajets et entretien compris) peut être inclus dans la
sauvegarde Android de ton compte Google, si elle est activée sur ton téléphone.

## Ce que tu peux partager toi-même

Rien ne part sans que tu touches le bouton et que tu choisisses où l'envoyer.

- **Le carnet d'entretien**, en PDF ou en tableau. Les prix n'y sont que si tu le demandes.
- **L'image ou le film d'un trajet.** Ils montrent la date, ta moto, la distance, la durée, la moyenne et la forme du
  parcours. Jamais d'adresse, d'heure ni de vitesse de pointe. La carte n'y est que si tu la demandes. Par défaut, 300 à
  700 m sont coupés au départ et à l'arrivée, pour ne pas montrer où tu habites. Le film est fabriqué sur ton téléphone.
- **Une sauvegarde** de tes notes et réglages. Elle ne contient ni tes tracés GPS, ni le Wi-Fi de ta moto, ni
  le point de ta maison, ni tes recherches. Le fichier n'est pas chiffré : range-le dans un endroit à toi.

## Ce qui sort du téléphone

| Service | Quand | Ce qui est transmis |
| --- | --- | --- |
| OpenFreeMap (et OpenStreetMap si OpenFreeMap ne répond pas) | Affichage d'une carte, y compris sur l'écran de la moto | La zone affichée, par carrés d'environ 1,7 km : le service peut donc voir par où tu passes, à cette précision. Aucun nom, aucun compte. Les carrés restent 30 jours sur le téléphone pour ne pas être redemandés ; les plus anciens sont effacés quand il y en a trop |
| Photon (Komoot), Nominatim (OpenStreetMap) | Recherche d'une adresse | Le texte cherché, parfois la zone autour de toi |
| OSRM, Valhalla (FOSSGIS), OpenRouteService si tu ajoutes ta clé | Calcul d'un itinéraire | Le départ, l'arrivée et les étapes |
| Overpass | Lieux proches, routes sinueuses | La zone de recherche |
| MET Norway (météo) | Toutes les 30 minutes environ, appli ouverte ou trajet en cours | Ta position arrondie à 1 km environ |
| Prix des carburants (data.economie.gouv.fr, ministère de l'Économie) | Quand tu ouvres l'onglet Carte, ou que tu touches « Chercher ici » | L'endroit cherché, arrondi à 1 km environ |
| Limitations de vitesse (nos propres fichiers, rangés chez GitHub) | Quand tu roules avec l'écran Route, au premier passage dans un carré de 55 km | Le numéro de ce carré, rien de plus précis. Le fichier reste deux mois sur le téléphone |
| Waze, Google Maps ou l'appli de navigation que tu as choisie | Quand tu cherches une destination dans l'onglet Carte, que tu touches « Y aller », ou que tu lances un road trip | Le texte cherché, l'endroit de la station, ou les points de passage du road trip (dix au plus). Motiq les donne à cette appli, sur ton téléphone ; ensuite, ce sont ses règles à elle. Tes quatre dernières recherches restent sur ton téléphone ; tu peux les effacer |
| Android Auto (Google) | Waze ou Google Maps sur la moto | Géré par Google et ces applis, selon leurs propres règles |

Comme pour tout site web, ces services voient aussi ton adresse IP. Motiq ne reçoit rien de tout cela.

Prix des carburants : ministère de l'Économie, « Prix des carburants en France, flux instantané », Licence Ouverte 2.0.
Limitations de vitesse : fabriquées à partir d'OpenStreetMap, © ses contributeurs, licence ODbL 1.0.

Le Wi-Fi de la moto n'a pas internet : pendant la connexion, l'appli demande à Android de garder les données
mobiles actives pour la carte et la météo. Elle les rend quelques minutes après la fin de la connexion.

## Les autorisations

| Autorisation | Pourquoi | Obligatoire ? |
| --- | --- | --- |
| Position précise | Enregistrer un trajet, trouver le Wi-Fi de la moto, te situer sur la carte | Oui pour ces fonctions |
| Appareil photo | Scanner le QR code de la moto. Aucune image n'est gardée | Non |
| Wi-Fi et appareils proches | Se connecter à l'écran de la moto | Oui pour l'écran de la moto |
| Bluetooth | Vérifier que le téléphone est appairé à la moto | Non |
| Micro | Commande vocale d'Android Auto, quand tu touches « Vocal » | Non |
| Notifications | Afficher qu'une connexion ou un trajet est en cours, avec un bouton d'arrêt, et tes rappels d'entretien | Recommandé |
| Démarrage du téléphone | Reprogrammer tes rappels après un redémarrage | Accordée par Android |
| Accès aux notifications | Lire le titre, l'artiste et la pochette du morceau en cours. Android ne propose pas d'autre moyen. Pendant que Motiq est affiché sur la moto, lire aussi le guidage de Google Maps, voir plus bas | Non |
| Capture d'écran | Mode miroir. Android te demande ton accord à chaque fois | Non |
| Affichage par-dessus les autres applis | Relancer Android Auto après un arrêt | Non |

Si tu refuses une autorisation, l'appli s'ouvre quand même : seule la fonction concernée manque.

## Le guidage de Google Maps

Quand un itinéraire est lancé dans Google Maps, Motiq le montre sur l'écran de la moto : la flèche, la distance, la
rue, l'heure d'arrivée et les kilomètres restants. Il les lit dans la notification de Google Maps, sur le téléphone,
et seulement pendant que Motiq est affiché sur la moto. **Rien n'est gardé, rien n'est envoyé.** Les notifications des
autres applis ne sont pas lues ; à partir d'Android 12, le téléphone ne nous donne même pas tes conversations. Pour
couper : Réglages de l'écran ▸ Guidage de Google Maps.

## Les autres motards, sur la carte

**Éteint pour l'instant.** Ces deux fonctions passent par un petit serveur qui n'est pas encore branché. Tant que
`app/src/main/assets/tdb/serveur.json` est vide, l'appli affiche « Bientôt » et n'envoie rien. Aucun motard inventé n'est
affiché. Une fois le serveur branché, voici ce qui se passera, et seulement si tu le demandes :

| Fonction | Ce qui part | Qui le voit | Effacé |
| --- | --- | --- | --- |
| **Mes potes** : une balade avec un code | Ta position exacte, ton pseudo et ta moto, chiffrés sur ton téléphone avec une clé tirée du code. Le serveur garde des boîtes fermées | Ceux qui ont le code de la balade | Dès que tu quittes, sinon deux heures après la dernière position. La balade s'arrête d'elle-même au bout de douze heures |
| **Autour de toi** | Ton pseudo, ta moto et ta position arrondie à 500 m environ | Les motards proches qui se montrent aussi. Le nom technique qui te désigne change chaque jour | Quinze minutes après la dernière position |

- Tu es **invisible au départ**. Il faut toucher « Apparaître sur la carte » pour être vu.
- **Chez toi** : la première fois, l'appli te demande si tu es chez toi. Si oui, plus rien ne part à moins de 1 km de ce
  point. Le point reste sur ton téléphone. S'il n'est pas noté, cette protection ne marche pas : note-le dans les réglages
  de la carte.
- À l'arrêt, tu disparais aussi, sauf si tu coupes ce réglage.
- Tu peux masquer quelqu'un : vous ne vous voyez plus, ni l'un ni l'autre. Tu peux signaler un pseudo : le signalement est
  gardé 30 jours.
- Le serveur est une base de données chez Supabase. Tout ce qu'il sait faire est dans `serveur/motiq.sql`.

## Contact

Responsable : **[NOM À COMPLÉTER]**. Écris à **[ADRESSE E-MAIL À COMPLÉTER]** pour toute question.
Code source : <https://github.com/GitMins2/open-cfmoto>

CFMOTO, MotoPlay, EasyConn, Android Auto, Google Maps et Waze sont des marques de leurs propriétaires.
Motiq n'est affiliée à aucun d'eux.
