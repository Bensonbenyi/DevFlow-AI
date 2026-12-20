/** 区分新建与幂等重放。 */
package io.devflow.domain;

public record Created(Job job,boolean fresh) {}
