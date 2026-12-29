package ru.vpa.porting.verification;

import com.google.gson.GsonBuilder;
import daikon.FileIO;
import daikon.inv.Invariant;
import daikon.inv.unary.scalar.LowerBound;
import daikon.inv.unary.scalar.OneOfScalar;
import daikon.inv.unary.scalar.UpperBound;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Reads native invariant objects; display is for humans, not a parsed expression. */
public class DaikonPredicates {
    record Variable(String name, String declaredType) {}
    record Condition(String variable, String operator, Object constant) {}
    record Predicate(String programPoint, int groupSamples, String kind, List<Variable> variables,
                     Condition condition, String display) {}

    private static Condition condition(Invariant invariant) {
        if (invariant.ppt.var_infos.length != 1) return null;
        var variable = invariant.ppt.var_infos[0];
        boolean bool = variable.type.toString().equals("boolean");
        if (!bool && invariant instanceof UpperBound bound)
            return new Condition(variable.name(), "<=", bound.max());
        if (!bool && invariant instanceof LowerBound bound)
            return new Condition(variable.name(), ">=", bound.min());
        if (invariant instanceof OneOfScalar values && values.num_elts() == 1) {
            long value = ((Number) values.elt(0)).longValue();
            Object constant = bool ? Boolean.valueOf(value != 0) : Long.valueOf(value);
            return new Condition(variable.name(), "==", constant);
        }
        return null; // Other native types remain available as metadata, without guessing a translation.
    }

    public static void main(String[] args) throws Exception {
        var points = FileIO.read_serialized_pptmap(Path.of(args[0]).toFile(), true);
        var predicates = new ArrayList<Predicate>();
        for (var point : points.ppt_all_iterable()) {
            for (var invariant : point.invariants_vector()) {
                if (!invariant.justified() || !invariant.isWorthPrinting()) continue;
                var variables = Arrays.stream(invariant.ppt.var_infos)
                    .map(v -> new Variable(v.name(), v.type.toString())).toList();
                predicates.add(new Predicate(point.name(), point.num_samples(),
                    invariant.getClass().getName(), variables, condition(invariant), invariant.format()));
            }
        }
        predicates.sort(Comparator.comparing(Predicate::programPoint).thenComparing(Predicate::display));
        var json = new GsonBuilder().serializeNulls().setPrettyPrinting().disableHtmlEscaping().create();
        Files.writeString(Path.of(args[1]), json.toJson(predicates) + "\n");
        System.out.println("Read " + predicates.size() + " predicates through the Daikon API -> " + args[1]);
    }
}
