package io.onde.sdk.annotations;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a method as an Onde event consumer (T33). Placeholder; element
 * fields such as {@code from} and {@code ordering} will be added with
 * the runtime that reads them.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface OndeConsumer {
}
