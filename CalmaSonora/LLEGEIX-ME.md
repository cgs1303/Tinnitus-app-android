# Calma sonora (Android)

App nativa per emmascarar el tinnitus: sorolls, tons, ambients, teràpia notch
calibrada i temporitzador de son. El so continua amb la pantalla apagada.

## Com obtenir l'APK

**Opció A: Android Studio**
1. Obre Android Studio > Open > tria aquesta carpeta.
2. Espera que sincronitzi Gradle (la primera vegada descarrega dependències).
3. Connecta el mòbil amb la depuració USB activada i prem Run (▶),
   o bé Build > Build App Bundle(s) / APK(s) > Build APK(s).

**Opció B: sense instal·lar res (GitHub)**
1. Puja aquesta carpeta a un repositori de GitHub.
2. A la pestanya Actions s'executa "Build APK" automàticament.
3. Quan acabi, descarrega l'artefacte "CalmaSonora-apk" i instal·la l'APK al mòbil
   (cal permetre "instal·lar apps de fonts desconegudes").

## Estructura
- `Engine.java`: motor de so (sorolls, tons, filtres notch i d'aguts, FFT).
- `SoundService.kt`: servei en primer pla amb AudioTrack i notificació.
- `MainActivity.kt`: interfície en Jetpack Compose (Sons, Mescla, Calibrar, Info).

Requisits: Android 8.0 o superior.
