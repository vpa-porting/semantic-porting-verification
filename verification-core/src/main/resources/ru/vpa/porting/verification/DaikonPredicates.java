package ru.vpa.porting.verification;

import com.google.gson.GsonBuilder;
import daikon.Daikon;
import daikon.FileIO;
import daikon.inv.Invariant;
import daikon.inv.unary.scalar.LowerBound;
import daikon.inv.unary.scalar.OneOfScalar;
import daikon.inv.unary.scalar.UpperBound;
import daikon.inv.unary.scalar.NonZero;
import daikon.inv.unary.string.OneOfString;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    private static final Map<String, String> RELATIONS = Map.of(
        "daikon.inv.binary.twoScalar.IntEqual", "==", "daikon.inv.binary.twoScalar.IntNonEqual", "!=",
        "daikon.inv.binary.twoScalar.IntLessThan", "<", "daikon.inv.binary.twoScalar.IntLessEqual", "<=",
        "daikon.inv.binary.twoScalar.IntGreaterThan", ">", "daikon.inv.binary.twoScalar.IntGreaterEqual", ">=",
        "daikon.inv.binary.twoString.StringEqual", "==", "daikon.inv.binary.twoString.StringNonEqual", "!=");
    private static final Set<String> UNARY = Set.of(UpperBound.class.getName(), LowerBound.class.getName(),
        NonZero.class.getName(), OneOfScalar.class.getName(), OneOfString.class.getName());

    private static boolean supported(String kind) { return UNARY.contains(kind) || RELATIONS.containsKey(kind); }

    private static String todo(String kind) {
        // TODO: implement and test every currently unconverted native family. The complete jar
        // inventory below registers each concrete class, including disabled and newly added types.
        if (kind.contains("Float")) return "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics";
        if (kind.contains("sequence") || kind.contains("Sequence"))
            return "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops";
        if (kind.contains("String") || kind.contains("string"))
            return "TODO: string predicate semantics and corresponding LibSL actions";
        if (kind.contains("Implication") || kind.contains("Joiner"))
            return "TODO: translate composed predicates and their guards";
        return "TODO: exact structured conversion and tests for " + kind;
    }

    private static Condition condition(Invariant invariant) {
        if (Arrays.stream(invariant.ppt.var_infos).anyMatch(v -> v.file_rep_type.toString().equals("hashcode")))
            return null; // Pointer identities are not ordinary numeric observations.
        var relation = RELATIONS.get(invariant.getClass().getName());
        if (relation != null && invariant.ppt.var_infos.length == 2)
            return new Condition(invariant.ppt.var_infos[0].name(), relation, null, invariant.ppt.var_infos[1].name());
        if (invariant.ppt.var_infos.length != 1) return null;
        var variable = invariant.ppt.var_infos[0];
        boolean bool = variable.type.toString().equals("boolean");
        if (!bool && invariant instanceof UpperBound bound)
            return new Condition(variable.name(), "<=", bound.max());
        if (!bool && invariant instanceof LowerBound bound)
            return new Condition(variable.name(), ">=", bound.min());
        if (!bool && invariant instanceof NonZero) return new Condition(variable.name(), "!=", 0L);
        var constants = new ArrayList<Object>();
        if (invariant instanceof OneOfScalar values) {
            for (int i = 0; i < values.num_elts(); i++) {
                long value = ((Number) values.elt(i)).longValue();
                constants.add(bool ? Boolean.valueOf(value != 0) : Long.valueOf(value));
            }
        } else if (invariant instanceof OneOfString values) {
            for (int i = 0; i < values.num_elts(); i++) constants.add(values.elt(i));
        }
        if (constants.isEmpty()) return null;
        return new Condition(variable.name(), constants.size() == 1 ? "==" : "in",
            constants.size() == 1 ? constants.get(0) : constants);
    }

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
                    result.put(name, new Support(name, registered.contains(name), supported(name) ? "supported" : "TODO",
                        supported(name) ? null : todo(name)));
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
                var condition = condition(invariant);
                predicates.add(new Predicate(point.name(), point.num_samples(),
                    invariant.getClass().getName(), variables, condition, invariant.format(),
                    invariant.justified(), invariant.isWorthPrinting(), condition == null
                        ? (supported(invariant.getClass().getName()) ? "TODO: unsupported variable representation for this instance" : todo(invariant.getClass().getName())) : null));
            }
        }
        predicates.sort(Comparator.comparing(Predicate::programPoint).thenComparing(Predicate::display));
        var json = new GsonBuilder().serializeNulls().setPrettyPrinting().disableHtmlEscaping().create();
        Files.writeString(Path.of(args[1]), utf8Json(json.toJson(predicates)));
        Files.writeString(Path.of(args[2]), utf8Json(json.toJson(inventory().values())));
        System.out.println("Read " + predicates.size() + " predicates through the Daikon API -> " + args[1]);
    }
}
