# Compile test for Worldgen Accelerator

Measures how long your graphics driver takes to compile the mod's largest GPU program, and whether cutting it into
several smaller programs is faster. It also checks that your card computes the right values. Nothing is installed, and
Minecraft is not touched.

## Steps

1. Put `run-compile-probe.bat` and `wgaccel-compileprobe.jar` in the same folder (Windows, Java 21 or newer; the Java of
   a Minecraft launcher is found by itself).
2. Close Minecraft and other heavy programs.
3. Double-click `run-compile-probe.bat` and wait for "Finished". It takes under a minute on an RX 9070 XT, and possibly
   several minutes on NVIDIA.
4. Send `wgaccel-compileprobe-result.txt`.

With several GPUs an NVIDIA one is taken first. Another one: `java -jar wgaccel-compileprobe.jar --device 1` (the numbers
are in the result).

On Linux or macOS: `java -jar wgaccel-compileprobe.jar`.

## Reading the result

- "merged tile noise" is how the next version compiles it, "old tile noise" how 0.77.0 does.
- Splitting is worth it if "at the same time (threads)" is clearly under 1.00 x the whole.
- If only "(processes)" is under 1.00, the driver compiles one program at a time in a process.
- Both "values" lines must say IDENTICAL.
