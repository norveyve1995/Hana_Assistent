# Hana 🌸

Asistente personal para Android: chat con personalidad (Gemini), voz, agenda con recordatorios y notas rápidas.

## Descargar
Ve a **Releases** (columna derecha del repositorio) y descarga el `.apk` más reciente desde el celular.

## Compilación
Cada cambio en `main` se compila solo con GitHub Actions (`.github/workflows/build.yml`) y publica un APK nuevo en Releases.

## Primer uso
1. Saca una API key gratis en aistudio.google.com → Get API key.
2. Abre Hana → pestaña ⚙️ Ajustes → pega la key y toca Guardar.
3. En Xiaomi/HyperOS: Información de la app → Inicio automático activado, Ahorro de batería "Sin restricciones", notificaciones permitidas.

## Manos libres (moto) 🏍️
- **"Oye Hana"**: en Ajustes activa *Escuchar "Oye Hana" todo el tiempo*. La detección funciona sin internet (modelo Vosk en español); la pregunta y la respuesta sí usan internet.
- **Botón del casco**: mantén presionado el botón de asistente del intercomunicador y elige Hana → *Siempre*.
- Hana usa el micrófono Bluetooth del casco mientras te escucha y te responde por el casco bajando el volumen de la música.
