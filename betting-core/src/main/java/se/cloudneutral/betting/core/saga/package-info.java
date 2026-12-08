/**
 * Persisted saga state for the coordinating services: one row per journey in the
 * {@code saga} table, compare-and-set state changes, and the deadline the reaper scans.
 */
package se.cloudneutral.betting.core.saga;
