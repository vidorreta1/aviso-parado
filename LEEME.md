# Aviso Parado (Android)

Avisa cuando llevas el coche parado cerca del límite (por defecto 9 min de aviso, 10 min de límite):
voz, alarma, vibración y un cartel encima de cualquier app (también encima de Moove Driver).
Se activa sola al abrir la app de conductor y funciona en segundo plano con la pantalla apagada.

## Conseguir el APK sin ordenador potente
1. Crea un repositorio nuevo en github.com (por ejemplo `aviso-parado`).
2. Sube todo el contenido de esta carpeta (incluida la carpeta oculta `.github`).
3. En la pestaña Actions se compila sola (unos 4 min). El APK aparece en Releases: `AvisoParado.apk`.

## Con Android Studio
Abre la carpeta y pulsa Run, o ejecuta `gradle :app:assembleDebug`.

## En el móvil
Instala el APK (permite «instalar apps desconocidas»), ábrela y pon en verde los 6 permisos.
Pulsa «Encender vigilancia». Desde ese momento se activa sola cada vez que abras Moove Driver.
