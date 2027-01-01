package io.ominicat.server;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;

/** Each test factory call owns a new processor even when several stages just forward frames. */
final class PassThrough implements Processor {
    @Override public void process(Frame frame, FrameSink next) throws Exception { next.accept(frame); }
}
