# dame2music

App Android ligera (Android 8 o superior) para buscar en YouTube, escuchar, y descargar música (M4A) o video (MP4).

- **Buscar**: autocompletado, vista previa, descarga y botón + (descarga y agrega al reproductor).
- **Reproductor (mp3)** y **Reproductor (mp4)**: listas sin conexión de música (sigue con la pantalla apagada) y de video (doble toque: ±10 s).
- **Descargas**: todo lo bajado, borrar del dispositivo y elegir carpeta (teléfono, microSD u otra).

Compilar (JDK 17 o superior y SDK de Android 36): `.\gradlew assembleRelease` → `app/build/outputs/apk/release/app-release.apk`

- Si las descargas dejan de funcionar porque YouTube cambió algo: subir la versión de `NewPipeExtractor`
  en `app/build.gradle` ([versiones](https://github.com/TeamNewPipe/NewPipeExtractor/releases)), aumentar `versionCode` y recompilar.
- Para firmar el APK hace falta un `keystore.properties` propio (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) y su clave;
  no están en el repositorio. Sin la misma clave no se puede actualizar una app ya instalada.
- NewPipeExtractor es GPL-3.0: si se distribuye la app, hay que ofrecer también el código.
