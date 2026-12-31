package com.hmbre.verify;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Changes in the ordinary course of things, whoever happens to be at work: a note of the ledger
 * inside a body, or an array that is used as a scratch pad. What is not marked like this is put back
 * when it was changed by someone else (see {@link BodyImage} and {@link Statics}).
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface Loose {
}
