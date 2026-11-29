# usb-serial-for-android (vendored)

Source: https://github.com/mik3y/usb-serial-for-android, commit 18be5076eac9609e05fc6f8eb8364c4c97a34695 (MIT, see LICENSE.txt).
Only `usbSerialForAndroid/src/main/java` is copied, to `java/`.

Local change, so it builds without AndroidX:
1. `driver/UsbSerialPort.java`: removed `import androidx.annotation.IntDef` and commented out the `@IntDef(...)`
   annotation on `Parity` (a source-only lint annotation; no behaviour change).
- Añadido BuildConfig.java (DEBUG=false) porque se compila sin Gradle.
