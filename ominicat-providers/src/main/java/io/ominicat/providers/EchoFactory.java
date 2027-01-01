package io.ominicat.providers;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.ConcurrentProcessorFactory;
import java.util.Map;

/** Offline passthrough stage for transport diagnostics. */
public final class EchoFactory implements ConcurrentProcessorFactory {
    @Override public String type() { return "echo"; }
    @Override public Processor create(Map<String, String> options) {
        if (!options.isEmpty()) Options.allowed(options);
        return new Echo();
    }

    // A stateless lambda may be shared. Pipeline stages must have distinct identities.
    private static final class Echo implements Processor {
        @Override public void process(Frame frame, FrameSink next) throws Exception { next.accept(frame); }
    }
}
