# VisionClick V3 — prototype Android

## Correctifs V3.1
- Sélection du rectangle refondue : le défilement de la page ne bloque plus le tracé, poignées pour redimensionner, déplacement du rectangle, zoom à 2 doigts, taille affichée en pixels.
- Nouveau mode « Dessiner en plein écran » pour tracer précisément un petit bouton.
- Barre d'état fixe en bas de l'écran, et défilement automatique vers la zone de dessin quand on choisit une capture.
- Correction d'un plantage de capture (bitmap recyclé quand le padding de ligne est nul).
- Correction d'un plantage à l'enregistrement d'un modèle couvrant toute l'image.
- Notification de capture : plus de notification bloquée, message final conservé.
- Marges des barres système (Android 15), demande de la permission de notification, rotation sans perte de l'image.

## Nouveautés de la version 3
- Interface réorganisée en sections : capture, liste des captures, création de modèles.
- Liste persistante des captures enregistrées, numérotées 1, 2, 3… dans l'ordre chronologique.
- Miniature et date affichées pour chaque capture.
- Appui sur une ligne pour charger la capture dans l'outil de sélection.
- Appui long sur une ligne pour ajouter ou modifier la note de tâche associée à cette capture.
- Bouton d'actualisation de la liste après une session de capture.
- Nombre de captures de 1 à 20, intervalle minimum 500 ms et délai initial configurable.
- Modèles de boutons conservés avec texte OCR et couleur moyenne.

## Compilation
Android Gradle Plugin 8.7.3, Gradle 8.9, Java 17, compileSdk 35.
GitHub Actions exécute `gradle assembleDebug` et publie l'APK comme artifact.

## Utilisation de la liste
1. Démarrer une série de captures et accepter l'autorisation Android.
2. Revenir dans VisionClick et appuyer sur « Actualiser la liste ».
3. Les images apparaissent sous les numéros 1, 2, 3…
4. Appuyer sur une image pour l'ouvrir dans la zone de sélection.
5. Faire un appui long sur une ligne pour écrire la tâche à associer à cette capture.

Les captures sont stockées dans le dossier privé de l'application :
`Android/data/com.visionclick.app/files/VisionClick/captures`

## Limites actuelles
- La liste numérotée et les notes de tâches sont fonctionnelles dans cette version.
- La reconnaissance automatique de correspondances entre les captures et les modèles (texte + couleur + forme) n'est pas encore intégrée.
- Les notes de tâches sont descriptives : le moteur n'exécute pas encore les scénarios conditionnels.
- Aucun clic automatique sur d'autres applications n'est effectué par cette version.
- Les captures nécessitent le consentement Android MediaProjection et peuvent être bloquées par des écrans sécurisés.

N'utiliser les captures et futures automatisations que sur des interfaces et comptes pour lesquels l'utilisateur est autorisé à intervenir.
