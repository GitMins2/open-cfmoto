# Motiq : confidentialité et autorisations

_Dernière mise à jour : 29 décembre 2026. Projet à relire avant toute diffusion._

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
- **L'image d'un trajet.** Elle montre la distance, la durée, la moyenne et la forme du parcours, sans adresse.
  La carte n'y est que si tu la demandes. Par défaut, 300 à 700 m sont coupés au départ et à l'arrivée, pour ne pas
  montrer où tu habites.
- **Une sauvegarde** de tes notes et réglages. Elle ne contient ni tes tracés GPS, ni le Wi-Fi de ta moto. Le
  fichier n'est pas chiffré : range-le dans un endroit à toi.

## Ce qui sort du téléphone

| Service | Quand | Ce qui est transmis |
| --- | --- | --- |
| OpenFreeMap (et OpenStreetMap si OpenFreeMap ne répond pas) | Affichage d'une carte, y compris sur l'écran de la moto | La zone affichée, par carrés d'environ 1,7 km : le service peut donc voir par où tu passes, à cette précision. Aucun nom, aucun compte. Les carrés restent 30 jours sur le téléphone pour ne pas être redemandés ; les plus anciens sont effacés quand il y en a trop |
| Photon (Komoot), Nominatim (OpenStreetMap) | Recherche d'une adresse | Le texte cherché, parfois la zone autour de toi |
| OSRM, Valhalla (FOSSGIS), OpenRouteService si tu ajoutes ta clé | Calcul d'un itinéraire | Le départ, l'arrivée et les étapes |
| Overpass | Lieux proches, routes sinueuses | La zone de recherche |
| MET Norway (météo) | Toutes les 30 minutes environ, appli ouverte ou trajet en cours | Ta position arrondie à 1 km environ |
| Android Auto (Google) | Waze ou Google Maps sur la moto | Géré par Google et ces applis, selon leurs propres règles |

Comme pour tout site web, ces services voient aussi ton adresse IP. Motiq ne reçoit rien de tout cela.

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

## La carte des motards

C'est une démo, rangée dans Réglages ▸ À propos : les motards affichés sont inventés et ta position n'est envoyée à personne. Cette page
sera mise à jour avant qu'une vraie carte n'existe.

## Contact

Responsable : **[NOM À COMPLÉTER]**. Écris à **[ADRESSE E-MAIL À COMPLÉTER]** pour toute question.
Code source : <https://github.com/GitMins2/open-cfmoto>

CFMOTO, MotoPlay, EasyConn, Android Auto, Google Maps et Waze sont des marques de leurs propriétaires.
Motiq n'est affiliée à aucun d'eux.
