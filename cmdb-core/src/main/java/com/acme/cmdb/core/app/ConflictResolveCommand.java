package com.acme.cmdb.core.app;

/**
 * One manual arbitration decision on an open conflict.
 *
 * <p>Decisions:</p>
 * <ul>
 *   <li>{@code candidate} - apply one of the recorded candidate values
 *       ({@code candidateIndex} required); the value is written through the
 *       normal CI write pipeline as a manual override, so history, outbox,
 *       validation and audit still apply;</li>
 *   <li>{@code keep} - accept the currently stored value, no write;</li>
 *   <li>{@code ignore} - drop the conflict without touching the CI.</li>
 * </ul>
 */
public record ConflictResolveCommand(String decision, Integer candidateIndex, String comment) {
}