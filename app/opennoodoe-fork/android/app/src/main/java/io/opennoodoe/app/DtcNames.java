package io.opennoodoe.app;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * What a fault code means, in Spanish (15-dic). Written for iBDoe, not copied from any list: the common GENERIC codes (the same for
 * every make) with their exact meaning, and for every other code its family, which the standard fixes by the first characters
 * (letter, generic or of the maker, system). The codes of the maker (P1xxx...) mean what the maker says: iBDoe does not know them.
 */
final class DtcNames {
    private DtcNames() {}

    private static final Map<String, String> NAMES = new HashMap<>();

    private static void put(String code, String text) { NAMES.put(code, text); }

    /** The five usual codes of a sensor: circuit, range or performance, low input, high input, intermittent. */
    private static void sensor(int first, String what) {
        String[] tail = {"circuito", "rango o funcionamiento", "entrada baja", "entrada alta", "circuito intermitente"};
        for (int i = 0; i < 5; i++) put(String.format(Locale.ROOT, "P%04d", first + i), what + ": " + tail[i]);
    }

    static {
        // fuel and air metering
        sensor(100, "Caudalímetro de aire (MAF)");
        sensor(105, "Sensor de presión del colector o barométrica");
        sensor(110, "Sensor de temperatura del aire de admisión");
        sensor(115, "Sensor de temperatura del refrigerante");
        sensor(120, "Sensor de posición de la mariposa A");
        put("P0125", "Refrigerante demasiado frío para regular la mezcla con la sonda lambda");
        put("P0128", "Termostato: el refrigerante no llega a su temperatura de trabajo");
        put("P0130", "Sonda lambda (banco 1, sensor 1): circuito");
        put("P0131", "Sonda lambda (banco 1, sensor 1): tensión baja");
        put("P0132", "Sonda lambda (banco 1, sensor 1): tensión alta");
        put("P0133", "Sonda lambda (banco 1, sensor 1): respuesta lenta");
        put("P0134", "Sonda lambda (banco 1, sensor 1): sin actividad");
        put("P0135", "Sonda lambda (banco 1, sensor 1): circuito del calentador");
        put("P0136", "Sonda lambda (banco 1, sensor 2): circuito");
        put("P0137", "Sonda lambda (banco 1, sensor 2): tensión baja");
        put("P0138", "Sonda lambda (banco 1, sensor 2): tensión alta");
        put("P0139", "Sonda lambda (banco 1, sensor 2): respuesta lenta");
        put("P0140", "Sonda lambda (banco 1, sensor 2): sin actividad");
        put("P0141", "Sonda lambda (banco 1, sensor 2): circuito del calentador");
        put("P0170", "Corrección de la mezcla (banco 1)");
        put("P0171", "Mezcla demasiado pobre (banco 1)");
        put("P0172", "Mezcla demasiado rica (banco 1)");
        put("P0173", "Corrección de la mezcla (banco 2)");
        put("P0174", "Mezcla demasiado pobre (banco 2)");
        put("P0175", "Mezcla demasiado rica (banco 2)");
        put("P0180", "Sensor de temperatura del combustible A: circuito");
        // injectors
        put("P0200", "Inyectores: circuito");
        for (int c = 1; c <= 4; c++) put("P020" + c, "Inyector del cilindro " + c + ": circuito o circuito abierto");
        put("P0217", "Motor demasiado caliente");
        put("P0219", "Motor pasado de vueltas");
        put("P0220", "Sensor de posición de la mariposa B: circuito");
        put("P0230", "Bomba de combustible: circuito primario");
        int[][] inj = {{1, 261}, {2, 264}, {3, 267}, {4, 270}};
        for (int[] i : inj) {
            put("P0" + i[1], "Inyector del cilindro " + i[0] + ": circuito, nivel bajo");
            put("P0" + (i[1] + 1), "Inyector del cilindro " + i[0] + ": circuito, nivel alto");
        }
        // ignition
        put("P0300", "Fallos de encendido en varios cilindros o al azar");
        for (int c = 1; c <= 4; c++) put("P030" + c, "Fallo de encendido en el cilindro " + c);
        put("P0325", "Sensor de detonación 1 (banco 1): circuito");
        sensor(335, "Sensor de posición del cigüeñal A");
        sensor(340, "Sensor de posición del árbol de levas A (banco 1)");
        put("P0350", "Bobinas de encendido: circuito");
        put("P0351", "Bobina de encendido A (cilindro 1): circuito");
        put("P0352", "Bobina de encendido B (cilindro 2): circuito");
        put("P0353", "Bobina de encendido C (cilindro 3): circuito");
        put("P0354", "Bobina de encendido D (cilindro 4): circuito");
        // emissions
        put("P0410", "Sistema de aire secundario");
        put("P0411", "Sistema de aire secundario: caudal incorrecto");
        put("P0412", "Sistema de aire secundario: circuito de la válvula A");
        put("P0420", "Catalizador por debajo de su rendimiento (banco 1)");
        put("P0440", "Sistema de vapores de combustible (EVAP)");
        put("P0441", "Sistema de vapores de combustible: purga incorrecta");
        put("P0443", "Sistema de vapores de combustible: circuito de la válvula de purga");
        // speed, idle, inputs
        put("P0500", "Sensor de velocidad del vehículo A");
        put("P0501", "Sensor de velocidad del vehículo A: rango o funcionamiento");
        put("P0502", "Sensor de velocidad del vehículo A: entrada baja");
        put("P0503", "Sensor de velocidad del vehículo A: señal intermitente, irregular o alta");
        put("P0505", "Control del ralentí");
        put("P0506", "Ralentí más bajo de lo esperado");
        put("P0507", "Ralentí más alto de lo esperado");
        put("P0508", "Control del ralentí: circuito, nivel bajo");
        put("P0509", "Control del ralentí: circuito, nivel alto");
        put("P0560", "Tensión del sistema");
        put("P0561", "Tensión del sistema inestable");
        put("P0562", "Tensión del sistema baja");
        put("P0563", "Tensión del sistema alta");
        // the engine unit
        put("P0600", "Enlace de comunicación serie");
        put("P0601", "Centralita: error de suma de control de la memoria");
        put("P0602", "Centralita: error de programación");
        put("P0603", "Centralita: error de la memoria de mantenimiento (KAM)");
        put("P0604", "Centralita: error de la memoria RAM");
        put("P0605", "Centralita: error de la memoria ROM");
        put("P0606", "Centralita: procesador");
        put("P0627", "Bomba de combustible A: circuito de mando abierto");
        put("P0650", "Testigo de avería: circuito de mando");
        put("P0700", "Sistema de control de la transmisión (su centralita guarda el detalle)");
        // network
        put("U0001", "Bus CAN de alta velocidad: comunicación");
        put("U0100", "Se ha perdido la comunicación con la centralita del motor");
        put("U0101", "Se ha perdido la comunicación con la centralita de la transmisión");
        put("U0121", "Se ha perdido la comunicación con el ABS");
        put("U0155", "Se ha perdido la comunicación con el cuadro de instrumentos");
    }

    /** The exact meaning of a generic code, or null when iBDoe does not have it (see {@link #family}). */
    static String describe(String code) {
        return code == null ? null : NAMES.get(code.toUpperCase(Locale.ROOT));
    }

    /** Generic (the same for every make): P0, P2, P34-P39, C0, B0, U0 and the reserved C3, B3, U3. The rest are of the maker. */
    static boolean generic(String code) {
        if (code == null || code.length() != 5) return false;
        char l = Character.toUpperCase(code.charAt(0)), d = code.charAt(1);
        if (l == 'P') return d == '0' || d == '2' || (d == '3' && "456789".indexOf(code.charAt(2)) >= 0);
        return d == '0' || d == '3';
    }

    /** The family of any code, from its first characters. */
    static String family(String code) {
        if (code == null || code.length() != 5) return "Código desconocido";
        char l = Character.toUpperCase(code.charAt(0));
        boolean gen = generic(code);
        switch (l) {
            case 'P':
                if (!gen) return "Motor y transmisión: código propio de la marca";
                switch (Character.toUpperCase(code.charAt(2))) {
                    case '0': case '1': return "Medición de aire y combustible";
                    case '2': return "Medición de aire y combustible (inyectores)";
                    case '3': return "Encendido o fallos de encendido";
                    case '4': return "Control de emisiones";
                    case '5': return "Velocidad, ralentí y entradas";
                    case '6': return "Centralita y salidas";
                    case '7': case '8': case '9': return "Transmisión";
                    case 'A': return "Propulsión híbrida";
                    default: return "Motor y transmisión";
                }
            case 'C': return gen ? "Chasis (frenos, ABS, suspensión…)" : "Chasis: código propio de la marca";
            case 'B': return gen ? "Carrocería (luces, cierres, airbag…)" : "Carrocería: código propio de la marca";
            default: return gen ? "Comunicación entre centralitas" : "Comunicación entre centralitas: código propio de la marca";
        }
    }

    /** What the window of codes says under a code: its meaning, or its family and that the exact meaning is not known. */
    static String text(String code) {
        String d = describe(code);
        if (d != null) return d;
        return family(code) + (generic(code) ? ". iBDoe no tiene su descripción exacta." : ". Su significado está en el manual de taller de la marca.");
    }
}
