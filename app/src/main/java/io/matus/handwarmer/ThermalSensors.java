package io.matus.handwarmer;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

final class ThermalSensors {
    static final String BATTERY = "BAT";
    static final String PROCESSOR = "AP";
    static final String CPU_HOTSPOT = "@cpu-hotspot";
    private static final Pattern CPU_ZONE = Pattern.compile("(?:cpu|cpuss)(?:[-_].*)?");
    private static final File THERMAL_DIRECTORY = new File("/sys/class/thermal");
    private List<File> cpuSensors;
    private static final Pattern READING = Pattern.compile(
            "Temperature\\{mValue=([-+0-9.eE]+), mType=(\\d+), mName=([^,}]+),");

    record Reading(String name, int type, float celsius) {
        String label() {
            return switch (name) {
                case CPU_HOTSPOT -> "CPU hotspot";
                case "BAT" -> "Battery";
                case "MAINBATRAW" -> "Main battery (raw)";
                case "PA" -> "Radio amplifier";
                case "SUBBAT" -> "Secondary battery";
                default -> switch (type) {
                    case 0 -> "CPU (" + name + ")";
                    case 1 -> "GPU (" + name + ")";
                    case 3 -> "Skin (" + name + ")";
                    case 4 -> "USB (" + name + ")";
                    default -> name;
                };
            };
        }
    }

    Map<String, Reading> read(boolean diagnosticsAllowed) {
        Map<String, Reading> readings = diagnosticsAllowed ? readDiagnostics() : new LinkedHashMap<>();
        float hotspot = readCpuHotspot();
        if (Float.isFinite(hotspot)) {
            readings.put(CPU_HOTSPOT, new Reading(CPU_HOTSPOT, 0, hotspot));
        }
        return readings;
    }

    private float readCpuHotspot() {
        if (cpuSensors == null) {
            cpuSensors = new ArrayList<>();
            File[] zones = THERMAL_DIRECTORY.listFiles((dir, name) -> name.startsWith("thermal_zone"));
            if (zones != null) {
                for (File zone : zones) {
                    String type = readLine(new File(zone, "type"));
                    if (type != null && CPU_ZONE.matcher(type).matches()) {
                        cpuSensors.add(new File(zone, "temp"));
                    }
                }
            }
        }

        float hottest = Float.NaN;
        for (File sensor : cpuSensors) {
            String line = readLine(sensor);
            if (line == null) {
                continue;
            }
            try {
                int milliCelsius = Integer.parseInt(line);
                if (milliCelsius >= -40_000 && milliCelsius <= 150_000) {
                    float celsius = milliCelsius / 1000f;
                    hottest = Float.isNaN(hottest) ? celsius : Math.max(hottest, celsius);
                }
            } catch (NumberFormatException ignored) {
                // An unavailable or malformed zone does not contribute to the hotspot.
            }
        }
        return hottest;
    }

    private static String readLine(File file) {
        try (var input = new BufferedReader(new FileReader(file), 128)) {
            String line = input.readLine();
            return line == null ? null : line.trim();
        } catch (IOException | SecurityException ignored) {
            return null;
        }
    }

    private static Map<String, Reading> readDiagnostics() {
        Map<String, Reading> readings = new LinkedHashMap<>();
        Process process = null;
        try {
            process = new ProcessBuilder("/system/bin/dumpsys", "-t", "1", "thermalservice")
                    .redirectErrorStream(true).start();
            try (BufferedReader input = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = input.readLine()) != null) {
                    var match = READING.matcher(line);
                    if (match.find()) {
                        float value = Float.parseFloat(match.group(1));
                        int type = Integer.parseInt(match.group(2));
                        String name = match.group(3);
                        if (Float.isFinite(value)) {
                            readings.put(name, new Reading(name, type, value));
                        }
                    }
                }
            }
        } catch (IOException | NumberFormatException ex) {
            readings.clear();
        } finally {
            if (process != null) {
                process.destroy();
            }
        }
        return readings;
    }
}
