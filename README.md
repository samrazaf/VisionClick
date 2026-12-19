# VisionClick V2 — prototype Android

## Fonctionnalités incluses
- Capture d’écran Android en série avec MediaProjection.
- Nombre configurable de 1 à 20 captures.
- Intervalle configurable, minimum imposé de 500 ms.
- Délai initial avant la première capture.
- Notification persistante pendant la session.
- Arrêt manuel depuis l’application.
- Import d'une capture et sélection d'une zone par rectangle.
- Enregistrement local de plusieurs modèles de boutons (texte OCR + couleur moyenne).

## Compilation avec GitHub Actions
Le projet utilise Android Gradle Plugin 8.7.3, Gradle 8.9, Java 17 et compileSdk 35.
Le workflow `.github/workflows/build.yml` doit installer `platforms;android-35` et `build-tools;35.0.0`, puis exécuter `gradle assembleDebug`.

## Où trouver les captures ?
Les captures sont enregistrées dans le stockage privé externe de l’application, dans :
`Android/data/com.visionclick.app/files/VisionClick/captures`
Selon Android, un gestionnaire de fichiers peut ne pas afficher directement ce dossier.

## Limites importantes de cette V2
- Les captures en série fonctionnent après consentement explicite à la boîte de dialogue Android MediaProjection.
- Android affiche une notification pendant la capture.
- Les modèles de boutons sont mémorisés (texte OCR et couleur moyenne), mais la recherche automatique de ces modèles dans chaque capture n'est pas encore implémentée.
- Le délai initial est appliqué avant le démarrage de la série. Le moteur de scénarios conditionnels et les clics via Accessibilité seront une étape ultérieure.
- Les captures peuvent être limitées ou masquées par certaines applications protégées et les écrans sécurisés Android.

N'utilise cette application que pour des captures et actions autorisées. Ne l'utilise pas pour automatiser du spam ou des interactions artificielles sur des services tiers.
