package io.matus.handwarmer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

final class ThermalSensors {
    static final String BATTERY = "BAT";
    static final String PROCESSOR = "AP";
    private static final Pattern READING = Pattern.compile(
            "Temperature\\{mValue=([-+0-9.eE]+), mType=(\\d+), mName=([^,}]+),");

    record Reading(String name, int type, float celsius) {
        String label() {
            return switch (name) {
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

    static Map<String, Reading> read() {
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
            return Map.of();
        } finally {
            if (process != null) {
                process.destroy();
            }
        }
        return readings;
    }
}
