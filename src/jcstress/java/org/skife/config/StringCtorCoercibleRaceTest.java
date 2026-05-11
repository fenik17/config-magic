package org.skife.config;

import java.lang.reflect.Constructor;

import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Description;
import org.openjdk.jcstress.annotations.Expect;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.LL_Result;

/**
 * Reproduces the data race in
 * {@code DefaultCoercibles.STRING_CTOR_COERCIBLE.accept(Class)} on the
 * real, unmodified library (config-magic 0.17 from Maven Central).
 *
 * <p>Each {@code @State} instance gets a fresh instance of the same
 * anonymous {@code Coercible} class as the one used by {@code STRING_CTOR_COERCIBLE}
 * (cloned by reflection), so concurrent JCStress trials don't fight over
 * one global cache.
 *
 * <p>Each trial pre-fills the per-instance cache to one entry below the
 * default {@link java.util.HashMap} resize threshold ({@code 0.75 × 16 = 12}).
 * The writer then accepts many fresh types in a row, repeatedly forcing
 * {@code resize()}; the reader concurrently accepts a pre-filled key.
 * If the reader observes the new bucket array before its entries have
 * finished migrating, {@code accept} either returns {@code null}
 * (containsKey=true, get=null) or — much more often — falls into the
 * fallback path that creates a brand-new {@code Coercer} instance
 * (containsKey=false). Both indicate that the cache lost an entry that
 * was logically present.
 */
@JCStressTest
@Description("Real DefaultCoercibles.STRING_CTOR_COERCIBLE.accept(Class) race on resize")
@Outcome(id = "OK, OK",        expect = Expect.ACCEPTABLE,
        desc = "no race observed (or resize was atomic with respect to this reader)")
@Outcome(id = "OK, NULL",      expect = Expect.FORBIDDEN,
        desc = "race: containsKey=true but get()=null while resize was in flight")
@Outcome(id = "OK, RECREATED", expect = Expect.FORBIDDEN,
        desc = "race: containsKey=false on a pre-filled key, fallback path created a fresh coercer")
@State
public class StringCtorCoercibleRaceTest {

    private static final Constructor<?> COERCIBLE_CTOR = lookupCoercibleCtor();

    /** Eleven types with a public {@code (String)} constructor — pre-filling
     *  with these leaves the cache one short of the default resize threshold. */
    private static final Class<?>[] PRE_FILL = {
            Long.class, Integer.class, Short.class, Byte.class, Double.class,
            Float.class, Boolean.class, java.io.File.class, StringBuilder.class,
            java.util.Date.class, java.sql.Date.class
    };

    /** Many distinct types — each accept call adds an entry, repeatedly crossing the resize threshold. */
    private static final Class<?>[] WRITER_TYPES = {
            java.math.BigInteger.class, java.math.BigDecimal.class,
            java.net.URI.class, java.util.UUID.class, java.util.Locale.class,
            Class.class, Object.class, Number.class, CharSequence.class,
            Iterable.class, Cloneable.class, Runnable.class, Comparable.class,
            java.io.Serializable.class, java.io.Closeable.class,
            java.lang.reflect.Method.class, java.lang.reflect.Field.class,
            java.lang.reflect.Constructor.class, java.lang.reflect.Modifier.class,
            java.lang.reflect.Array.class, java.lang.reflect.AccessibleObject.class
    };

    private final Coercible<?> coercible;
    private final Coercer<?> expectedLongCoercer;

    public StringCtorCoercibleRaceTest() {
        try {
            coercible = (Coercible<?>) COERCIBLE_CTOR.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
        for (Class<?> c : PRE_FILL) {
            coercible.accept(c);
        }
        expectedLongCoercer = coercible.accept(Long.class);
    }

    @Actor
    public void writer(LL_Result r) {
        for (Class<?> t : WRITER_TYPES) {
            coercible.accept(t);
        }
        r.r1 = "OK";
    }

    @Actor
    public void reader(LL_Result r) {
        Coercer<?> c = coercible.accept(Long.class);
        if (c == null) {
            r.r2 = "NULL";
        } else if (c == expectedLongCoercer) {
            r.r2 = "OK";
        } else {
            r.r2 = "RECREATED";
        }
    }

    private static Constructor<?> lookupCoercibleCtor() {
        try {
            Constructor<?> c = DefaultCoercibles.STRING_CTOR_COERCIBLE.getClass().getDeclaredConstructor();
            c.setAccessible(true);
            return c;
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }
}
