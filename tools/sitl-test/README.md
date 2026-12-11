# Prueba de la app ArduPilot contra SITL

Ejecuta el `ArduLink` real de la app en el PC (JVM) contra ArduPilot SITL por TCP: conexión, subida de la
misión generada por el planificador, inicio, pausa/reanudar, RTL, aterrizar y desarmado.
`stubs/` son sustitutos mínimos de `Handler`, `Looper` y `Context` de Android.

```sh
# 1. ArduPilot SITL
git clone --depth 1 -b Copter-4.5 https://github.com/ArduPilot/ardupilot && cd ardupilot
git submodule update --init --depth 1 modules/waf modules/mavlink modules/DroneCAN/*
./waf configure --board sitl && ./waf copter plane
build/sitl/bin/arducopter --model + --home 39.8628,-4.0273,530,0 \
  --defaults Tools/autotest/default_params/copter.parm -I0 &

# 2. App + prueba
FLAVOR=ardupilot bash build-local/build_apk.sh            # deja las clases en $OUT/ardupilot/classes
javac -d stubs-out $(find stubs -name '*.java')
kotlinc Harness.kt -cp "stubs-out:$OUT/ardupilot/classes:$ANDROID_JAR" -d harness-out
java -cp "stubs-out:harness-out:$OUT/ardupilot/classes:$STDLIB_JAR" HarnessKt copter      # o copter-rtl, plane, plane-land, vtol, vtol-land
```

Ala fija: añade `TKOFF_THR_MINACC 15` a los parámetros (la app no arma sin él) y lanza `shove.py`, que pone
`TKOFF_THR_MINACC 0` una vez armado para que el avión simulado despegue por pista (SITL no simula el lanzamiento a mano).

VTOL (Swan K1 y otros QuadPlane): `build/sitl/bin/arduplane --model quadplane --defaults Tools/autotest/default_params/quadplane.parm -I0`
y `HarnessKt vtol`. El modelo `quadplane-copter_tailsitter` de SITL (el tipo del Swan K1) arma y acelera los motores, pero el
modelo físico no levanta del suelo (pasa igual con pymavlink a mano); la misión se ha probado con el QuadPlane normal.
Ojo: ese modelo se anuncia como MAV_TYPE 1 (avión); la app lo reconoce como VTOL al leer Q_ENABLE.

## PX4 (HEQ Swan K1)

El Swan K1 lleva PX4, no ArduPilot. Prueba contra PX4 SITL con su simulador interno SIH (sin Gazebo):

```sh
git clone --depth 1 -b v1.15.4 https://github.com/PX4/PX4-Autopilot px4 && cd px4
git submodule update --init --recursive --depth 1
(cd platforms/nuttx/NuttX/nuttx && git tag nuttx-11.0.0)   # el clon superficial no trae la etiqueta
sleep infinity | make px4_sitl sihsim_xvert &               # tailsitter; sihsim_quadx para multirrotor
python3 px4_relax_checks.py                                 # en una máquina lenta el estimador no se estabiliza
java -cp … HarnessKt vtol udp
```

Comprobado (v0.3.0): conexión «PX4 VTOL», misión aceptada (sin la casa en el ítem 0, despegue VTOL con posición),
modo Misión, armado, «Executing Mission» y subida a 30 m. Con 2 núcleos SIH no va en tiempo real y el tailsitter
simulado pierde el control tras despegar: es el simulador, no la misión.
