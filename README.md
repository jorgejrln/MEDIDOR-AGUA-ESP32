# 💧 Medidor de agua con ESP32 y caudalímetro

Medidor de flujo de agua con un **ESP32** y un **caudalímetro de pulsos** (tipo YF-S201).
El ESP32 cuenta los pulsos, calcula el caudal (L/min) y los litros totales, y sirve un
**tablero web en vivo** por WiFi que se abre desde la laptop o el celular.
Incluye una **app Android** que encuentra el ESP32 sola en la red y abre el tablero.

## Contenido

| Carpeta | Qué es |
|---|---|
| `firmware/esp32_caudalimetro/` | Sketch principal **con WiFi**: tablero web, calibración y ajustes guardados en el ESP32 |
| `app_android/` | Código de la app Android (Java puro, sin librerías extra) |
| `apk/MedidorAgua.apk` | App ya compilada, lista para instalar |

## Material

- ESP32 (DevKit)
- Caudalímetro de pulsos tipo YF-S201 (≈ 450 pulsos por litro)
- Resistencias de 10 kΩ y 15 kΩ (divisor de voltaje)
- Cable USB y jumpers

## Conexiones

El sensor trabaja a 5 V y su señal sale a 5 V, pero el ESP32 solo aguanta 3.3 V en sus pines.
Por eso la señal pasa por un **divisor de voltaje** (5 V × 15k / (10k + 15k) = 3 V):

```
Caudalímetro              ESP32
-----------              -----
Rojo (+5V)  ───────────  VIN / 5V
Negro (GND) ───────────  GND
Amarillo (señal) ──[10kΩ]──┬──  GPIO27
                           │
                         [15kΩ]
                           │
                          GND
```

## Cargar el firmware

1. Instala el [Arduino IDE](https://www.arduino.cc/en/software) y el soporte de ESP32
   (Gestor de tarjetas → **esp32** de Espressif). No se necesitan librerías extra.
2. En `firmware/esp32_caudalimetro/`, copia `secretos.ejemplo.h` como **`secretos.h`**
   y escribe el nombre y la clave de tu WiFi (red de **2.4 GHz**).
   `secretos.h` está en `.gitignore`, así tu clave nunca se sube al repositorio.
3. Abre `esp32_caudalimetro.ino`, elige la placa **ESP32 Dev Module** y el puerto, y súbelo.
4. Abre el Monitor Serie a **115200**: ahí sale la dirección para entrar.

## Usar el tablero

- **Si se conectó a tu WiFi:** abre `http://medidoragua.local` o la IP que sale en el Monitor Serie.
- **Si no encontró tu WiFi:** el ESP32 crea su propia red
  - Red: `MedidorAgua` · Clave: `agua1234`
  - Abre `http://192.168.4.1`

El tablero muestra caudal, total, pulsos por segundo, tiempo con flujo y una gráfica de los
últimos 60 s. Permite poner el total en cero, descargar un CSV y cambiar los pulsos por litro.
Los ajustes y el total se guardan en el ESP32 (no se pierden al desconectarlo).

### Calibración con cubeta

1. Presiona **Empezar**.
2. Llena una cubeta de volumen conocido (por ejemplo 10 L).
3. Escribe los litros reales y presiona **Terminar y calcular**.

El ESP32 calcula y guarda los pulsos por litro reales de tu sensor.

## App Android

**Instalar:** pasa `apk/MedidorAgua.apk` al celular y ábrelo (hay que permitir
"instalar apps de origen desconocido").

**Usar:** conecta el celular a la **misma red WiFi** que el ESP32, abre la app y busca el medidor.
La app lo encuentra por mDNS y, si no, escaneando la red; también se puede escribir la IP a mano.

> En redes escolares o públicas a veces los dispositivos no se pueden ver entre sí.
> En ese caso usa la red propia del ESP32 (`MedidorAgua`) o el hotspot de un celular.

**Compilar** (opcional; requiere JDK 17 y el Android SDK con la plataforma 34):

```bash
cd app_android
# crea local.properties con la ruta de tu SDK, por ejemplo:
# sdk.dir=C\:/Users/TU_USUARIO/Android/Sdk
./gradlew assembleDebug
# el APK queda en app/build/outputs/apk/debug/app-debug.apk
```

## Cómo funciona

- El caudalímetro tiene una turbina con un imán; cada vuelta genera pulsos.
  Más agua → más pulsos por segundo.
- El ESP32 cuenta los pulsos con una **interrupción** en GPIO27 (filtra rebotes de menos de 1 ms).
- Cada 200 ms calcula: `caudal (L/min) = pulsos por segundo × 60 / pulsos por litro`,
  promediando el último segundo para que la gráfica se vea suave.
- El tablero web consulta `/api` cinco veces por segundo.

### API del ESP32

| Ruta | Respuesta |
|---|---|
| `GET /api` | `{"hz", "q" (L/min), "total" (L), "pulsos", "seg", "ppl"}` en JSON |
| `GET /set?ppl=450` | Guarda los pulsos por litro |
| `GET /reset` | Pone el total en cero |
