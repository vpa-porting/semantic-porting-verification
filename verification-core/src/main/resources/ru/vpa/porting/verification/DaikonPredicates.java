package ru.vpa.porting.verification;

import com.google.gson.GsonBuilder;
import daikon.Daikon;
import daikon.FileIO;
import daikon.inv.Invariant;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarFile;
import java.util.stream.Collectors;

/** Reads native invariant objects; display is for humans, not a parsed expression. */
public class DaikonPredicates {
    record Variable(String name, String declaredType) {}
    record Condition(String variable, String operator, Object constant, String otherVariable) {
        Condition(String variable, String operator, Object constant) { this(variable, operator, constant, null); }
    }
    record Predicate(String programPoint, int groupSamples, String kind, List<Variable> variables,
                     Condition condition, String display, boolean justified, boolean worthPrinting, String todo) {}
    record Support(String kind, boolean registered, String status, String todo) {}

    private static Map<String, Support> inventory() throws Exception {
        Daikon.setup_proto_invs();
        var registered = Daikon.proto_invs.stream().map(v -> v.getClass().getName()).collect(Collectors.toSet());
        var result = new TreeMap<String, Support>();
        var jar = Path.of(Invariant.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        try (var archive = new JarFile(jar.toFile())) {
            for (var entry : archive.stream().filter(e -> e.getName().startsWith("daikon/inv/") && e.getName().endsWith(".class")).toList()) {
                var name = entry.getName().replace('/', '.').replaceFirst("\\.class$", "");
                var type = Class.forName(name, false, Invariant.class.getClassLoader());
                if (Invariant.class.isAssignableFrom(type) && !Modifier.isAbstract(type.getModifiers()))
                    result.put(name, new Support(name, registered.contains(name), DaikonPredicateCatalog.supported(name) ? "supported" : "TODO",
                        DaikonPredicateCatalog.supported(name) ? null : DaikonPredicateCatalog.todo(name)));
            }
        }
        return result;
    }

    private static String utf8Json(String json) {
        var result = new StringBuilder();
        for (char c : json.toCharArray()) {
            if (Character.isSurrogate(c)) result.append(String.format("\\u%04x", (int) c));
            else result.append(c);
        }
        return result.append('\n').toString();
    }

    public static void main(String[] args) throws Exception {
        var points = FileIO.read_serialized_pptmap(Path.of(args[0]).toFile(), true);
        var predicates = new ArrayList<Predicate>();
        for (var point : points.ppt_all_iterable()) {
            for (var invariant : point.invariants_vector()) {
                var variables = Arrays.stream(invariant.ppt.var_infos)
                    .map(v -> new Variable(v.name(), v.type.toString())).toList();
                var condition = DaikonPredicateCatalog.convert(invariant);
                predicates.add(new Predicate(point.name(), point.num_samples(),
                    invariant.getClass().getName(), variables, condition, invariant.format(),
                    invariant.justified(), invariant.isWorthPrinting(), condition == null
                        ? DaikonPredicateCatalog.todo(invariant.getClass().getName()) : null));
            }
        }
        predicates.sort(Comparator.comparing(Predicate::programPoint).thenComparing(Predicate::display));
        var json = new GsonBuilder().serializeNulls().setPrettyPrinting().disableHtmlEscaping().create();
        Files.writeString(Path.of(args[1]), utf8Json(json.toJson(predicates)));
        Files.writeString(Path.of(args[2]), utf8Json(json.toJson(inventory().values())));
        System.out.println("Read " + predicates.size() + " predicates through the Daikon API -> " + args[1]);
    }
}
