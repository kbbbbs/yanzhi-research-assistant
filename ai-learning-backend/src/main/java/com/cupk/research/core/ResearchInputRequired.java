package com.cupk.research.core;

/** A task can preserve its outputs while the user supplies a missing input or confirms a new scope. */
public class ResearchInputRequired extends RuntimeException {
    public ResearchInputRequired(String message) { super(message); }
}
