package ru.vpa.porting.verification;

import daikon.inv.Invariant;
import daikon.inv.unary.scalar.LowerBound;
import daikon.inv.unary.scalar.OneOfScalar;
import daikon.inv.unary.scalar.UpperBound;
import daikon.inv.unary.string.OneOfString;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Explicit conversion catalog for Daikon 5.9.2: 274 concrete classes, 13 implementations, 261 TODOs.
 * Each native class has its own entry. New jar classes remain visible as uncatalogued TODOs.
 * A supported class can still have an unsupported instance representation (e.g. hashcode).
 */
final class DaikonPredicateCatalog {
    private record Rule(Function<Invariant, DaikonPredicates.Condition> converter, String todo) {}

    private static final Map<String, Rule> RULES = Map.ofEntries(
        // daikon.inv
        pending("daikon.inv.AndJoiner", "TODO: translate composed predicates and their guards"),
        pending("daikon.inv.DummyInvariant", "TODO: exact structured conversion and tests for daikon.inv.DummyInvariant"),
        pending("daikon.inv.Equality", "TODO: exact structured conversion and tests for daikon.inv.Equality"),
        pending("daikon.inv.GuardingImplication", "TODO: translate composed predicates and their guards"),
        pending("daikon.inv.Implication", "TODO: translate composed predicates and their guards"),

        // daikon.inv.binary.sequenceScalar
        pending("daikon.inv.binary.sequenceScalar.Member", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.sequenceScalar.MemberFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.sequenceScalar.SeqFloatEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.sequenceScalar.SeqFloatGreaterEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.sequenceScalar.SeqFloatGreaterThan", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.sequenceScalar.SeqFloatLessEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.sequenceScalar.SeqFloatLessThan", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.sequenceScalar.SeqIntEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.sequenceScalar.SeqIntGreaterEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.sequenceScalar.SeqIntGreaterThan", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.sequenceScalar.SeqIntLessEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.sequenceScalar.SeqIntLessThan", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),

        // daikon.inv.binary.sequenceString
        pending("daikon.inv.binary.sequenceString.MemberString", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),

        // daikon.inv.binary.twoScalar
        pending("daikon.inv.binary.twoScalar.FloatEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoScalar.FloatGreaterEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoScalar.FloatGreaterThan", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoScalar.FloatLessEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoScalar.FloatLessThan", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoScalar.FloatNonEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        implemented("daikon.inv.binary.twoScalar.IntEqual", invariant -> relation(invariant, "==")),
        implemented("daikon.inv.binary.twoScalar.IntGreaterEqual", invariant -> relation(invariant, ">=")),
        implemented("daikon.inv.binary.twoScalar.IntGreaterThan", invariant -> relation(invariant, ">")),
        implemented("daikon.inv.binary.twoScalar.IntLessEqual", invariant -> relation(invariant, "<=")),
        implemented("daikon.inv.binary.twoScalar.IntLessThan", invariant -> relation(invariant, "<")),
        implemented("daikon.inv.binary.twoScalar.IntNonEqual", invariant -> relation(invariant, "!=")),
        pending("daikon.inv.binary.twoScalar.LinearBinary", "TODO: exact structured conversion and tests for daikon.inv.binary.twoScalar.LinearBinary"),
        pending("daikon.inv.binary.twoScalar.LinearBinaryFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoScalar.NumericFloat$Divides", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoScalar.NumericFloat$Square", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoScalar.NumericFloat$ZeroTrack", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoScalar.NumericInt$BitwiseAndZero", "TODO: exact structured conversion and tests for daikon.inv.binary.twoScalar.NumericInt$BitwiseAndZero"),
        pending("daikon.inv.binary.twoScalar.NumericInt$BitwiseComplement", "TODO: exact structured conversion and tests for daikon.inv.binary.twoScalar.NumericInt$BitwiseComplement"),
        pending("daikon.inv.binary.twoScalar.NumericInt$BitwiseSubset", "TODO: exact structured conversion and tests for daikon.inv.binary.twoScalar.NumericInt$BitwiseSubset"),
        pending("daikon.inv.binary.twoScalar.NumericInt$Divides", "TODO: exact structured conversion and tests for daikon.inv.binary.twoScalar.NumericInt$Divides"),
        pending("daikon.inv.binary.twoScalar.NumericInt$ShiftZero", "TODO: exact structured conversion and tests for daikon.inv.binary.twoScalar.NumericInt$ShiftZero"),
        pending("daikon.inv.binary.twoScalar.NumericInt$Square", "TODO: exact structured conversion and tests for daikon.inv.binary.twoScalar.NumericInt$Square"),
        pending("daikon.inv.binary.twoScalar.NumericInt$ZeroTrack", "TODO: exact structured conversion and tests for daikon.inv.binary.twoScalar.NumericInt$ZeroTrack"),

        // daikon.inv.binary.twoSequence
        pending("daikon.inv.binary.twoSequence.PairwiseFloatEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.PairwiseFloatGreaterEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.PairwiseFloatGreaterThan", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.PairwiseFloatLessEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.PairwiseFloatLessThan", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.PairwiseIntEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseIntGreaterEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseIntGreaterThan", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseIntLessEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseIntLessThan", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseLinearBinary", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseLinearBinaryFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.PairwiseNumericFloat$Divides", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.PairwiseNumericFloat$Square", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.PairwiseNumericFloat$ZeroTrack", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.PairwiseNumericInt$BitwiseAndZero", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseNumericInt$BitwiseComplement", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseNumericInt$BitwiseSubset", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseNumericInt$Divides", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseNumericInt$ShiftZero", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseNumericInt$Square", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseNumericInt$ZeroTrack", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseString$SubString", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseStringEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseStringGreaterEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseStringGreaterThan", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseStringLessEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.PairwiseStringLessThan", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.Reverse", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.ReverseFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.SeqSeqFloatEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.SeqSeqFloatGreaterEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.SeqSeqFloatGreaterThan", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.SeqSeqFloatLessEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.SeqSeqFloatLessThan", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.SeqSeqIntEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.SeqSeqIntGreaterEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.SeqSeqIntGreaterThan", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.SeqSeqIntLessEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.SeqSeqIntLessThan", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.SeqSeqStringEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.SeqSeqStringGreaterEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.SeqSeqStringGreaterThan", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.SeqSeqStringLessEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.SeqSeqStringLessThan", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.SubSequence", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.SubSequenceFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.SubSet", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.SubSetFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.SuperSequence", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.SuperSequenceFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.binary.twoSequence.SuperSet", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.binary.twoSequence.SuperSetFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),

        // daikon.inv.binary.twoString
        pending("daikon.inv.binary.twoString.StdString$SubString", "TODO: string predicate semantics and corresponding LibSL actions"),
        implemented("daikon.inv.binary.twoString.StringEqual", invariant -> relation(invariant, "==")),
        pending("daikon.inv.binary.twoString.StringGreaterEqual", "TODO: string predicate semantics and corresponding LibSL actions"),
        pending("daikon.inv.binary.twoString.StringGreaterThan", "TODO: string predicate semantics and corresponding LibSL actions"),
        pending("daikon.inv.binary.twoString.StringLessEqual", "TODO: string predicate semantics and corresponding LibSL actions"),
        pending("daikon.inv.binary.twoString.StringLessThan", "TODO: string predicate semantics and corresponding LibSL actions"),
        implemented("daikon.inv.binary.twoString.StringNonEqual", invariant -> relation(invariant, "!=")),

        // daikon.inv.ternary.threeScalar
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseAndLong_xyz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseAndLong_xyz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseAndLong_yxz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseAndLong_yxz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseAndLong_zxy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseAndLong_zxy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseOrLong_xyz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseOrLong_xyz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseOrLong_yxz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseOrLong_yxz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseOrLong_zxy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseOrLong_zxy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseXorLong_xyz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseXorLong_xyz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseXorLong_yxz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseXorLong_yxz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseXorLong_zxy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$BitwiseXorLong_zxy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$DivisionLong_xyz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$DivisionLong_xyz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$DivisionLong_xzy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$DivisionLong_xzy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$DivisionLong_yxz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$DivisionLong_yxz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$DivisionLong_yzx", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$DivisionLong_yzx"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$DivisionLong_zxy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$DivisionLong_zxy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$DivisionLong_zyx", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$DivisionLong_zyx"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$GcdLong_xyz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$GcdLong_xyz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$GcdLong_yxz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$GcdLong_yxz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$GcdLong_zxy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$GcdLong_zxy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$LogicalAndLong_xyz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$LogicalAndLong_xyz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$LogicalAndLong_yxz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$LogicalAndLong_yxz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$LogicalAndLong_zxy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$LogicalAndLong_zxy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$LogicalOrLong_xyz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$LogicalOrLong_xyz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$LogicalOrLong_yxz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$LogicalOrLong_yxz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$LogicalOrLong_zxy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$LogicalOrLong_zxy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$LogicalXorLong_xyz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$LogicalXorLong_xyz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$LogicalXorLong_yxz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$LogicalXorLong_yxz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$LogicalXorLong_zxy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$LogicalXorLong_zxy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$LshiftLong_xyz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$LshiftLong_xyz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$LshiftLong_xzy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$LshiftLong_xzy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$LshiftLong_yxz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$LshiftLong_yxz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$LshiftLong_yzx", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$LshiftLong_yzx"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$LshiftLong_zxy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$LshiftLong_zxy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$LshiftLong_zyx", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$LshiftLong_zyx"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$MaximumLong_xyz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$MaximumLong_xyz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$MaximumLong_yxz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$MaximumLong_yxz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$MaximumLong_zxy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$MaximumLong_zxy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$MinimumLong_xyz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$MinimumLong_xyz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$MinimumLong_yxz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$MinimumLong_yxz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$MinimumLong_zxy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$MinimumLong_zxy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$ModLong_xyz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$ModLong_xyz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$ModLong_xzy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$ModLong_xzy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$ModLong_yxz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$ModLong_yxz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$ModLong_yzx", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$ModLong_yzx"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$ModLong_zxy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$ModLong_zxy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$ModLong_zyx", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$ModLong_zyx"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$MultiplyLong_xyz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$MultiplyLong_xyz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$MultiplyLong_yxz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$MultiplyLong_yxz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$MultiplyLong_zxy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$MultiplyLong_zxy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$PowerLong_xyz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$PowerLong_xyz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$PowerLong_xzy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$PowerLong_xzy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$PowerLong_yxz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$PowerLong_yxz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$PowerLong_yzx", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$PowerLong_yzx"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$PowerLong_zxy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$PowerLong_zxy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$PowerLong_zyx", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$PowerLong_zyx"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$RshiftSignedLong_xyz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$RshiftSignedLong_xyz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$RshiftSignedLong_xzy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$RshiftSignedLong_xzy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$RshiftSignedLong_yxz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$RshiftSignedLong_yxz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$RshiftSignedLong_yzx", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$RshiftSignedLong_yzx"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$RshiftSignedLong_zxy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$RshiftSignedLong_zxy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$RshiftSignedLong_zyx", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$RshiftSignedLong_zyx"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$RshiftUnsignedLong_xyz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$RshiftUnsignedLong_xyz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$RshiftUnsignedLong_xzy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$RshiftUnsignedLong_xzy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$RshiftUnsignedLong_yxz", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$RshiftUnsignedLong_yxz"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$RshiftUnsignedLong_yzx", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$RshiftUnsignedLong_yzx"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$RshiftUnsignedLong_zxy", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$RshiftUnsignedLong_zxy"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinary$RshiftUnsignedLong_zyx", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.FunctionBinary$RshiftUnsignedLong_zyx"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$DivisionDouble_xyz", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$DivisionDouble_xzy", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$DivisionDouble_yxz", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$DivisionDouble_yzx", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$DivisionDouble_zxy", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$DivisionDouble_zyx", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$MaximumDouble_xyz", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$MaximumDouble_yxz", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$MaximumDouble_zxy", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$MinimumDouble_xyz", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$MinimumDouble_yxz", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$MinimumDouble_zxy", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$MultiplyDouble_xyz", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$MultiplyDouble_yxz", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$MultiplyDouble_zxy", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$PowerDouble_xyz", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$PowerDouble_xzy", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$PowerDouble_yxz", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$PowerDouble_yzx", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$PowerDouble_zxy", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.FunctionBinaryFloat$PowerDouble_zyx", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.ternary.threeScalar.LinearTernary", "TODO: exact structured conversion and tests for daikon.inv.ternary.threeScalar.LinearTernary"),
        pending("daikon.inv.ternary.threeScalar.LinearTernaryFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),

        // daikon.inv.unary.scalar
        pending("daikon.inv.unary.scalar.CompleteOneOfScalar", "TODO: exact structured conversion and tests for daikon.inv.unary.scalar.CompleteOneOfScalar"),
        pending("daikon.inv.unary.scalar.IsPointer", "TODO: exact structured conversion and tests for daikon.inv.unary.scalar.IsPointer"),
        implemented("daikon.inv.unary.scalar.LowerBound", invariant -> scalar(invariant, ">=", ((LowerBound) invariant).min())),
        pending("daikon.inv.unary.scalar.LowerBoundFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.scalar.Modulus", "TODO: exact structured conversion and tests for daikon.inv.unary.scalar.Modulus"),
        pending("daikon.inv.unary.scalar.NonModulus", "TODO: exact structured conversion and tests for daikon.inv.unary.scalar.NonModulus"),
        implemented("daikon.inv.unary.scalar.NonZero", invariant -> scalar(invariant, "!=", 0L)),
        pending("daikon.inv.unary.scalar.NonZeroFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.scalar.OneOfFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        implemented("daikon.inv.unary.scalar.OneOfScalar", invariant -> oneOfScalar((OneOfScalar) invariant)),
        implemented("daikon.inv.unary.scalar.Positive", invariant -> scalar(invariant, ">", 0L)),
        pending("daikon.inv.unary.scalar.RangeFloat$EqualMinusOne", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.scalar.RangeFloat$EqualOne", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.scalar.RangeFloat$EqualZero", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.scalar.RangeFloat$GreaterEqual64", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.scalar.RangeFloat$GreaterEqualZero", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        implemented("daikon.inv.unary.scalar.RangeInt$BooleanVal", invariant -> range(invariant, 1L)),
        implemented("daikon.inv.unary.scalar.RangeInt$Bound0_63", invariant -> range(invariant, 63L)),
        implemented("daikon.inv.unary.scalar.RangeInt$EqualMinusOne", invariant -> scalar(invariant, "==", -1L)),
        implemented("daikon.inv.unary.scalar.RangeInt$EqualOne", invariant -> scalar(invariant, "==", 1L)),
        implemented("daikon.inv.unary.scalar.RangeInt$EqualZero", invariant -> scalar(invariant, "==", 0L)),
        pending("daikon.inv.unary.scalar.RangeInt$Even", "TODO: exact structured conversion and tests for daikon.inv.unary.scalar.RangeInt$Even"),
        implemented("daikon.inv.unary.scalar.RangeInt$GreaterEqual64", invariant -> scalar(invariant, ">=", 64L)),
        implemented("daikon.inv.unary.scalar.RangeInt$GreaterEqualZero", invariant -> scalar(invariant, ">=", 0L)),
        pending("daikon.inv.unary.scalar.RangeInt$PowerOfTwo", "TODO: exact structured conversion and tests for daikon.inv.unary.scalar.RangeInt$PowerOfTwo"),
        implemented("daikon.inv.unary.scalar.UpperBound", invariant -> scalar(invariant, "<=", ((UpperBound) invariant).max())),
        pending("daikon.inv.unary.scalar.UpperBoundFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),

        // daikon.inv.unary.sequence
        pending("daikon.inv.unary.sequence.CommonFloatSequence", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.CommonSequence", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltLowerBound", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltLowerBoundFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.EltNonZero", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltNonZeroFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.EltOneOf", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltOneOfFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.EltRangeFloat$EqualMinusOne", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.EltRangeFloat$EqualOne", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.EltRangeFloat$EqualZero", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.EltRangeFloat$GreaterEqual64", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.EltRangeFloat$GreaterEqualZero", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.EltRangeInt$BooleanVal", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltRangeInt$Bound0_63", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltRangeInt$EqualMinusOne", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltRangeInt$EqualOne", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltRangeInt$EqualZero", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltRangeInt$Even", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltRangeInt$GreaterEqual64", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltRangeInt$GreaterEqualZero", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltRangeInt$PowerOfTwo", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltUpperBound", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltUpperBoundFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.EltwiseFloatEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.EltwiseFloatGreaterEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.EltwiseFloatGreaterThan", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.EltwiseFloatLessEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.EltwiseFloatLessThan", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.EltwiseIntEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltwiseIntGreaterEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltwiseIntGreaterThan", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltwiseIntLessEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.EltwiseIntLessThan", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.NoDuplicates", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.NoDuplicatesFloat", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.OneOfFloatSequence", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.OneOfSequence", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.SeqIndexFloatEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.SeqIndexFloatGreaterEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.SeqIndexFloatGreaterThan", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.SeqIndexFloatLessEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.SeqIndexFloatLessThan", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.SeqIndexFloatNonEqual", "TODO: preserve Daikon floating-point tolerance, NaN and signed-zero semantics"),
        pending("daikon.inv.unary.sequence.SeqIndexIntEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.SeqIndexIntGreaterEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.SeqIndexIntGreaterThan", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.SeqIndexIntLessEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.SeqIndexIntLessThan", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.sequence.SeqIndexIntNonEqual", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),

        // daikon.inv.unary.string
        pending("daikon.inv.unary.string.CompleteOneOfString", "TODO: string predicate semantics and corresponding LibSL actions"),
        implemented("daikon.inv.unary.string.OneOfString", invariant -> oneOfString((OneOfString) invariant)),
        pending("daikon.inv.unary.string.PrintableString", "TODO: string predicate semantics and corresponding LibSL actions"),

        // daikon.inv.unary.stringsequence
        pending("daikon.inv.unary.stringsequence.CommonStringSequence", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.stringsequence.EltOneOfString", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops"),
        pending("daikon.inv.unary.stringsequence.OneOfStringSequence", "TODO: sequence quantifiers, membership, order and alias semantics; LibSL has no loops")
    );

    private static Map.Entry<String, Rule> implemented(String kind, Function<Invariant, DaikonPredicates.Condition> converter) {
        return Map.entry(kind, new Rule(converter, null));
    }

    private static Map.Entry<String, Rule> pending(String kind, String todo) {
        return Map.entry(kind, new Rule(null, todo));
    }

    static Set<String> knownKinds() { return RULES.keySet(); }

    static boolean supported(String kind) {
        var rule = RULES.get(kind);
        return rule != null && rule.converter() != null;
    }

    static String todo(String kind) {
        var rule = RULES.get(kind);
        if (rule == null) return "TODO: uncatalogued Daikon invariant class: " + kind;
        return rule.todo() != null ? rule.todo() : "TODO: unsupported variable representation for this instance";
    }

    static DaikonPredicates.Condition convert(Invariant invariant) {
        // Native pointer hashes cannot be interpreted as ordinary scalar values.
        if (Arrays.stream(invariant.ppt.var_infos).anyMatch(variable -> variable.file_rep_type.toString().equals("hashcode")))
            return null;
        var rule = RULES.get(invariant.getClass().getName());
        return rule == null || rule.converter() == null ? null : rule.converter().apply(invariant);
    }

    private static DaikonPredicates.Condition relation(Invariant invariant, String operator) {
        var variables = invariant.ppt.var_infos;
        return variables.length == 2
            ? new DaikonPredicates.Condition(variables[0].name(), operator, null, variables[1].name()) : null;
    }

    private static DaikonPredicates.Condition scalar(Invariant invariant, String operator, long value) {
        var variables = invariant.ppt.var_infos;
        if (variables.length != 1) return null;
        if (variables[0].type.toString().equals("boolean"))
            return (operator.equals("==") || operator.equals("!=")) && (value == 0 || value == 1)
                ? new DaikonPredicates.Condition(variables[0].name(), operator, value != 0) : null;
        return new DaikonPredicates.Condition(variables[0].name(), operator, value);
    }

    private static DaikonPredicates.Condition range(Invariant invariant, long maximum) {
        var variable = invariant.ppt.var_infos[0];
        return variable.type.toString().equals("boolean")
            ? oneOf(invariant, List.of(false, true))
            : new DaikonPredicates.Condition(variable.name(), "between", List.of(0L, maximum));
    }

    private static DaikonPredicates.Condition oneOfScalar(OneOfScalar invariant) {
        if (invariant.ppt.var_infos.length != 1) return null;
        boolean bool = invariant.ppt.var_infos[0].type.toString().equals("boolean");
        var constants = new ArrayList<Object>();
        for (int index = 0; index < invariant.num_elts(); index++) {
            long value = ((Number) invariant.elt(index)).longValue();
            constants.add(bool ? Boolean.valueOf(value != 0) : Long.valueOf(value));
        }
        return oneOf(invariant, constants);
    }

    private static DaikonPredicates.Condition oneOfString(OneOfString invariant) {
        if (invariant.ppt.var_infos.length != 1) return null;
        var constants = new ArrayList<Object>();
        for (int index = 0; index < invariant.num_elts(); index++) constants.add(invariant.elt(index));
        return oneOf(invariant, constants);
    }

    private static DaikonPredicates.Condition oneOf(Invariant invariant, List<Object> constants) {
        return constants.isEmpty() ? null : new DaikonPredicates.Condition(invariant.ppt.var_infos[0].name(),
            constants.size() == 1 ? "==" : "in", constants.size() == 1 ? constants.get(0) : constants);
    }
}
