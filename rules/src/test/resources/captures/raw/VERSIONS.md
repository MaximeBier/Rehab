# Versions capturées

Toutes les captures de ce dossier sont anonymisées par `AnonymizeCaptures` (`CaptureAnonymizer`) : les dumps
uiautomator (`*.xml`) comme les captures Rehab (`v07_*.json`). Textes, descriptions et indices deviennent des jetons
`t<n>`/`d<n>`/`h<n>` (n = rang du nœud), sauf les libellés d'interface lus par les règles (`CaptureAnonymizer.KEEP`) ;
identifiants, classes, bounds et états sont conservés.

## Dumps uiautomator (`*.xml`)

Date : 2026-09-20
Appareil : Pixel 6a, Android 17, locale fr-FR

| App | Package | Version |
|---|---|---|
| Instagram | com.instagram.android | 447.0.0.55.81 |
| X | com.twitter.android | 12.27.0-prod.01 |

## Captures v0.7 (`v07_*.json`)

Date : 2026-11-21. Appareil : Pixel 6a, Android 17, locale fr-FR. Captures Rehab (écran Debug, nœuds visibles
seulement).

| App | Version | Captures |
|---|---|---|
| Instagram | 456.1.0.56.78 | v07_ig_home, v07_ig_explore, v07_ig_reel, v07_ig_dm_list, v07_ig_dm_thread, v07_ig_dm_profile (profil ouvert depuis une conversation), v07_ig_dm_reel, v07_ig_dm_reel_swipe (Reel partagé ouvert depuis une conversation, puis Reel suivant) |
| X | 12.45.1-prod.01 | v07_x_home, v07_x_search, v07_x_dm_list, v07_x_dm_thread |

## Captures v0.8 (`v08_*.json`)

Date : 2026-12-01. Appareil : Pixel 6a, Android 17, locale fr-FR. Captures Rehab (écran Debug, nœuds visibles
seulement), écrans ouverts depuis une conversation (mémoire des messages).

| App | Version | Captures |
|---|---|---|
| Instagram | 457.0.0.55.73 | v08_ig_dm_list, v08_ig_dm_thread, v08_ig_dm_thread_shared (Reel et post partagés), v08_ig_dm_thread_top_card (carte de profil en haut de conversation), v08_ig_dm_thread_group, v08_ig_dm_photo, v08_ig_dm_photo_group, v08_ig_dm_video (vidéo privée en lecture), v08_ig_dm_emoji_keyboard (conversation, clavier sur la page des emojis), v08_ig_dm_details (détails de la conversation, depuis l'en-tête), v08_ig_dm_reel, v08_ig_dm_post, v08_ig_dm_profile (ouverts depuis une conversation) |
