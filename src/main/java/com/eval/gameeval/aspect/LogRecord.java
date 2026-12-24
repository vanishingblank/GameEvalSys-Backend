package com.eval.gameeval.aspect;

import java.lang.annotation.*;

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface LogRecord {
    String module() default "";

    String value() default "";

    /** Disable body and exception details when the operation processes private content. */
    boolean includePayload() default true;
}

