package io.ominicat.core.spi;

/**
 * Optional opt-in for factories that support overlapping type and create calls,
 * including concurrent calls on the same instance. Each processor must own its
 * mutable state. Implementations cannot assume serialization with other factories.
 * This says nothing about concurrent use of a processor after construction.
 */
public interface ConcurrentProcessorFactory extends ProcessorFactory { }
