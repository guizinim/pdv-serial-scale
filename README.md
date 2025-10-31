# Scale (pdvserialscale)

This repository contains an Android app (Kotlin + native C/C++) to communicate with scales/serial ports over USB/COM. It uses JNI to expose serial read/write functions from the native layer implemented in C++ (`comserial`).

## Quick overview

- Package: `com.example.pdvserialscale` (see `app/src/main/AndroidManifest.xml`).
- Main UI/logic: `app/src/main/java/com/example/pdvserialscale/MainActivity.kt`.
- Native (JNI) code: `app/src/main/cpp/comserial.cpp`.

The app detects USB devices (intent filter for `USB_DEVICE_ATTACHED`) and also exposes JNI functions to connect/read/write COM ports.

## Requirements

- JDK (11+ recommended) and Android SDK.
- Android NDK (to build native parts) — install via SDK Manager or configure in Android Studio.
- Gradle wrapper present: use `gradlew.bat` on Windows.
- Android device with USB host (or emulator with proper support) and USB debugging enabled.

## How to build (Windows / PowerShell)

1. Open a PowerShell window at the project root (`Balança`).
2. Build a debug APK:

```powershell
.\gradlew.bat assembleDebug
```

3. Install on a connected device via adb:

```powershell
.\gradlew.bat installDebug
# or install the APK manually:
# adb install -r app\build\outputs\apk\debug\app-debug.apk
```

Note: the build will include native code if configured (NDK/ExternalNativeBuild). Check `app/build.gradle` if you see NDK-related errors.

## Where to find artifacts

- APKs: `app/build/outputs/apk/` (debug/release depending on build).
- Generated native libs: `app/build/intermediates/` (depending on Gradle/NDK configuration).

## Where the UI is addressed in code

Where the UI is updated/controlled in the app:

```638:666:app/src/main/java/com/example/pdvserialscale/MainActivity.kt
private fun setStatus(text: String) {
    txtStatus.text = "Status: $text"
    Log.d("MainActivity", "Status: $text")
}

private fun logLine(msg: String) {
    val timestamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
    runOnUiThread {
        txtLog.append("[$timestamp] $msg\n")
        val lines = txtLog.text.toString().lines()
        if (lines.size > 50) {
            val newText = lines.takeLast(50).joinToString("\n")
            txtLog.text = newText
        }
        scrollView.post {
            scrollView.fullScroll(ScrollView.FOCUS_DOWN)
        }
    }
    Log.d("MainActivity", msg)
}
```

```447:460:app/src/main/java/com/example/pdvserialscale/MainActivity.kt
private fun atualizarUI(peso: Double) {
    if (UsbHelper.verificarEstabilidade(leituras, peso)) {
        txtPeso.text = UsbHelper.formatarPeso(peso)
        setStatus("Peso estável: ${UsbHelper.formatarPeso(peso)}")
    } else {
        txtPeso.text = "Instável"
        setStatus("Peso instável - aguardando estabilização")
    }
}
```

Tip: The above method updates `txtPeso` and status according to stability; logs are appended by `logLine` and auto-scrolled.

## Code snippets — USB and RS232 (COM) connection

Relevant snippets showing where USB connection is handled (via `usb-serial`) and where RS232/COM is handled via JNI (`comserial`).

- `MainActivity.kt` — BroadcastReceiver registration for USB events:

```kotlin
private fun registerUsbReceivers() {
    val filter = IntentFilter().apply {
        addAction(ACTION_USB_PERMISSION)
        addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
        addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
    }
    registerReceiver(usbReceiver, filter)
}

private val usbReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        when (intent?.action) {
            ACTION_USB_PERMISSION -> { /* handle permission and call abrirPortaSerial() */ }
            UsbManager.ACTION_USB_DEVICE_ATTACHED -> { procurarDispositivos() }
            UsbManager.ACTION_USB_DEVICE_DETACHED -> { desconectarDispositivo() }
        }
    }
}
```

- `MainActivity.kt` — probing and opening USB-Serial device:

```kotlin
private fun procurarDispositivos() {
    val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
    // ... pick a valid driver and inform the user
}

private fun abrirPortaSerial() {
    val connection = usbManager.openDevice(driver.device)
    serialPort = driver.ports[0]
    serialPort?.open(connection)
    serialPort?.dtr = false
    serialPort?.rts = false
    serialPort?.setParameters(2400, UsbSerialPort.DATABITS_8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
    iniciarLeituraSerial()
}
```

- `MainActivity.kt` — PRT3 read loop (USB):

```kotlin
private fun iniciarLeituraSerial() {
    readingJob = ioScope.launch {
        val buffer = ByteArray(256)
        // send ENQ (0x05) periodically
        port.write(byteArrayOf(0x05), 500)
        val numBytes = port.read(buffer, 500)
        if (numBytes > 0) {
            val data = buffer.copyOf(numBytes)
            // parse and update UI
        }
    }
}
```

- `MainActivity.kt` — native lib loading and JNI declarations:

```kotlin
companion object {
    init {
        try { System.loadLibrary("comserial") } catch (e: Throwable) { /* log */ }
    }
}

// JNI declarations
external fun conectarPortaComJNI(porta: String): Boolean
external fun lerDadosComJNI(): ByteArray
external fun escreverDadosComJNI(dados: ByteArray): Boolean
external fun desconectarPortaComJNI()
```

- `app/src/main/cpp/comserial.cpp` — connecting/opening COM port (snippet):

```cpp
JNIEXPORT jboolean JNICALL
Java_com_example_pdvserialscale_MainActivity_conectarPortaComJNI(JNIEnv *env, jobject thiz, jstring porta) {
    const char *porta_str = env->GetStringUTFChars(porta, 0);
    com_fd = open(porta_str, O_RDWR | O_NOCTTY | O_NONBLOCK);
    // try alternatives (/dev/ttyS*, /dev/ttyMT*, /dev/ttyUSB*, ...)
    // configure termios (baud, parity, bits) and return JNI_TRUE if ok
}
```

- `app/src/main/cpp/comserial.cpp` — COM read/write (snippets):

```cpp
JNIEXPORT jbyteArray JNICALL
Java_com_example_pdvserialscale_MainActivity_lerDadosComJNI(JNIEnv *env, jobject thiz) {
    if (!com_connected) return env->NewByteArray(0);
    char buffer[512];
    int bytes_read = read(com_fd, buffer, sizeof(buffer));
    if (bytes_read > 0) { /* retorna jbyteArray com os dados */ }
    return env->NewByteArray(0);
}

JNIEXPORT jboolean JNICALL
Java_com_example_pdvserialscale_MainActivity_escreverDadosComJNI(JNIEnv *env, jobject thiz, jbyteArray dados) {
    // get bytes from jbyteArray and write(com_fd, bytes, len)
}
```

Quick notes:
- For USB (via `com.hoho.android.usbserial`), connection and reading happen in `abrirPortaSerial()` and `iniciarLeituraSerial()` in `MainActivity.kt`.
- For direct RS232/COM on the device (no USB-serial driver or native port), the flow uses JNI: `conectarPortaComJNI`, `lerDadosComJNI`, `escreverDadosComJNI` implemented in `comserial.cpp`.

