# Brancher « Mes potes » et « Autour de toi »

Compte environ dix minutes. Rien n'est à payer pour commencer. Sans cette étape, l'appli marche normalement : ces deux
parties affichent « Bientôt », et rien n'est envoyé.

1. Crée un compte et un projet sur <https://supabase.com>. Choisis une région en Europe, et l'offre gratuite.
2. Dans le projet : **SQL Editor ▸ New query**. Colle tout le fichier `motiq.sql`, puis **Run**. La dernière ligne doit dire
   que tout s'est bien passé. On peut le relancer sans rien perdre.
3. Dans **Project Settings ▸ API Keys**, copie l'adresse du projet et la clé **publique** (elle commence par
   `sb_publishable_`). Ne prends jamais la clé secrète (`sb_secret_` ou `service_role`).
4. Colle-les ici, dans `app/src/main/assets/tdb/serveur.json` :

   ```json
   {"url": "https://ton-projet.supabase.co", "cle": "sb_publishable_..."}
   ```

5. Enregistre dans la branche `tableau-de-bord`. L'appli se fabrique toute seule, comme d'habitude.

**Un projet gratuit s'endort.** Sans activité pendant une semaine, Supabase le met en pause, après un e-mail d'avertissement.
On le relance depuis le tableau de bord de Supabase. En attendant, l'appli dit que le serveur ne répond pas.

**Pourquoi la clé publique peut être visible de tous.** Elle est faite pour être dans une appli. Elle n'ouvre aucune table :
seulement les six fonctions écrites à la fin de `motiq.sql`, avec leurs limites.

**À faire avant d'ouvrir au public** : relire `CONFIDENTIALITE.md`, et y écrire qui est responsable et comment le joindre.
