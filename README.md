# VisionClick V4 — prototype Android

Application qui **capture l'écran, retrouve des boutons enregistrés et exécute des scénarios SI / SINON**,
avec une **bulle flottante par-dessus les autres applications**, un **verrouillage tactile** et un retour rapide
vers l'application utilisée juste avant.

## Nouveautés V4
- **Captures limitées à 50** (par série et en stock total). Suppression d'une capture ou de toutes.
- **Boutons nommés** (Commencer, Tâche suivante, Actualiser ou nom libre), avec **image enregistrée**, texte OCR,
  couleur moyenne, position ; **modification** (nom, seuil de ressemblance, OCR) et **suppression**.
- **Recherche d'un bouton dans l'écran** : comparaison d'image (grossier puis précis) + contrôle de couleur,
  puis recherche du texte (OCR) en secours. Résultat « trouvé / non trouvé » avec position.
- **Moteur de scénario** : étapes *Attendre (3, 5, 10 s ou libre)*, *Ouvrir une application*,
  *Revenir à l'application précédente*, *Condition SI le bouton est visible*.
  Chaque condition a une branche **ALORS** et une branche **SINON**, composées d'actions :
  cliquer sur le bouton trouvé, cliquer sur un autre bouton, attendre, revérifier (N fois),
  aller à l'étape n, ouvrir une appli, revenir à l'appli précédente, passer, arrêter.
  « Attendre jusqu'à N s que le bouton apparaisse » est réglable par condition.
- **Confirmation avant clic** (option par condition) : boîte ✔ CONFIRMER / Passer / Stop dans la bulle.
- **Bulle flottante** : choisir le scénario (◀ ▶), démarrer, pause, stop, verrouiller, appli précédente,
  rouvrir VisionClick. Elle se déplace en faisant glisser son en-tête.
- **Condition bien visible** : la bulle affiche l'étape, la ligne **SI …**, **ALORS …**, **SINON …**
  (la branche active est surlignée en vert / orange) et un bandeau de couleur
  (🔎 recherche, ⏳ pas encore affiché, ✔ TROUVÉ, ✖ NON TROUVÉ, 👆 clic…). Un cadre vert est dessiné
  autour du bouton trouvé.
- **Verrouillage de l'écran** : une couche invisible plein écran absorbe toutes les touches de l'utilisateur
  (cadre orange en bord d'écran). Seule la bulle reste utilisable ; pour déverrouiller il faut **maintenir
  1,5 s** le bouton 🔓. Option « verrouiller pendant l'exécution » par scénario. Le verrou est levé
  automatiquement à la fin ou à l'arrêt.
- Notification avec bouton **ARRÊTER** (sécurité supplémentaire).

## Mise en route
1. Section 00 : autoriser **l'affichage par-dessus les applications** et activer le
   **service d'accessibilité « VisionClick »**.
   Android 13+ (APK installé hors Play Store) : Réglages → Applications → VisionClick → ⋮ →
   *Autoriser les paramètres restreints*, puis activer le service.
2. Capturer l'écran de l'autre application (section 01), ouvrir une capture (02),
   tracer le rectangle autour du bouton, le nommer et l'enregistrer (03).
3. Créer un scénario (05) ou générer l'exemple (nécessite les boutons *Commencer*, *Tâche suivante*, *Actualiser*).
4. Lancer le scénario depuis la liste ou depuis la bulle flottante (06).

### Exemple de condition
> **SI** « Tâche suivante » est visible (attend jusqu'à 10 s qu'il apparaisse)
> **ALORS** cliquer sur le bouton trouvé
> **SINON** cliquer sur « Actualiser » → attendre 5 s → revérifier (jusqu'à 5 fois)

## Compilation
Android Gradle Plugin 8.7.3, Gradle 8.9, Java 17, compileSdk 35, **minSdk 30** (Android 11 : requis par
`takeScreenshot` du service d'accessibilité). Dépendances ajoutées : kotlinx-coroutines-android.
`gradle assembleDebug` produit l'APK (workflow GitHub Actions inchangé).

## Limites à connaître
- Android limite les captures du service d'accessibilité à environ **1 par seconde** : la vérification
  d'une condition se fait donc toutes les ~1,2 s.
- Les écrans protégés (`FLAG_SECURE` : banque, DRM, certaines applis) renvoient une capture vide : le bouton
  sera « non trouvé » (la bulle l'indique).
- La détection d'image suppose la **même résolution/orientation** que celle des captures d'origine.
- Pendant un clic automatique (~0,1 s) le verrou laisse passer les touches pour que le geste atteigne
  l'application : un appui de l'utilisateur à cet instant précis n'est pas bloqué.
- Pour voir ou toucher l'application cible, la bulle se masque quelques instants pendant chaque capture.
- Certaines applications interdisent l'automatisation dans leurs conditions d'utilisation, et Google Play
  restreint les services d'accessibilité : à utiliser uniquement sur des applications et comptes pour lesquels
  vous êtes autorisé à intervenir.
- Les captures manuelles sont dans `Android/data/com.visionclick.app/files/VisionClick/captures`.
