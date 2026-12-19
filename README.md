# Traductor flotante (versión de prueba)

App de Android que traduce en tiempo real el texto que aparece en pantalla, en cualquier app o juego, y muestra la traducción **debajo** del texto original. Pensada para aprender portugués, italiano o mandarín desde el español.

## Cómo funciona
- Botón **Traductor** en los ajustes rápidos (el panel que se baja desde arriba) para encender y apagar.
- Android pide permiso para grabar la pantalla cada vez que se enciende.
- Lee el texto con ML Kit (en el teléfono), lo traduce con ML Kit Translate (descarga el idioma la primera vez, unos 30 MB) y dibuja cajitas amarillas debajo.
- En mandarín añade pinyin (Android 10 o superior).
- Burbuja flotante: cambiar idioma, "Tocar para escuchar", "Escuchar todo", pausar y apagar.
- Notificación fija con Pausar, Escuchar todo y Apagar.

## Compilar
GitHub Actions compila el APK en cada push (pestaña Actions, artefacto `traductor-apk`).

La clave `app/debug.keystore` es solo de prueba y está en el repo a propósito para que cada versión se instale encima de la anterior.
