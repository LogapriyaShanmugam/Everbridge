package warning.validation;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.constraints.AssertTrue;
import java.lang.reflect.RecordComponent;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Checks an object against the Bean Validation constraints declared on it. Records call this at
 * the end of their constructor, so the annotations are the single statement of each rule and an
 * object that breaks one cannot exist, with or without Spring.
 */
public final class Constraints {

    /** Message for an ID that must be above zero; the field name and the value are added by {@link #check}. */
    public static final String POSITIVE = "must be positive";
    /** Message for a count or offset that may be zero but not below it. */
    public static final String NOT_NEGATIVE = "must not be negative";

    /** Built once; a Validator is thread-safe. */
    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    private Constraints() {
    }

    /**
     * Returns the value if it satisfies its constraints, otherwise throws IllegalArgumentException.
     * When several rules are broken the message names one: the first field in declaration order,
     * and a rule that spans several fields only when every single field is valid.
     */
    public static <T> T check(T value) {
        Set<ConstraintViolation<T>> violations = VALIDATOR.validate(value);
        if (!violations.isEmpty()) {
            List<String> fields = fieldNames(value.getClass());
            ConstraintViolation<T> first = violations.stream()
                    .min(Comparator.<ConstraintViolation<T>>comparingInt(violation -> position(fields, violation))
                            .thenComparing(ConstraintViolation::getMessage))
                    .orElseThrow();
            throw new IllegalArgumentException(describe(first));
        }
        return value;
    }

    /** "limit must be between 1 and 50, got 51"; a cross-field rule states itself in full. */
    private static String describe(ConstraintViolation<?> violation) {
        if (violation.getConstraintDescriptor().getAnnotation() instanceof AssertTrue) {
            return violation.getMessage();
        }
        return violation.getPropertyPath() + " " + violation.getMessage() + ", got " + violation.getInvalidValue();
    }

    private static List<String> fieldNames(Class<?> type) {
        RecordComponent[] components = type.getRecordComponents();
        return components == null ? List.of() : Stream.of(components).map(RecordComponent::getName).toList();
    }

    /** The field's place in the record; anything that is not a field (a cross-field rule) sorts last. */
    private static int position(List<String> fields, ConstraintViolation<?> violation) {
        int index = fields.indexOf(violation.getPropertyPath().toString());
        return index < 0 ? Integer.MAX_VALUE : index;
    }
}
