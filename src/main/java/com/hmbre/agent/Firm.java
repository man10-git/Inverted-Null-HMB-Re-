package com.hmbre.agent;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A static field that never goes back: one that is not final is never null again once it was set,
 * and a list, set or map in a final one never gets shorter. Whatever is different was done by
 * somebody else and is put back ({@code Statics}).
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface Firm {}
