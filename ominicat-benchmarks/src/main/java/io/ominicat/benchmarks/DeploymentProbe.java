package io.ominicat.benchmarks;

import io.ominicat.core.Frame;

/** Pin a standalone benchmark JAR to one complete server distribution per fork. */
final class DeploymentProbe {
    private DeploymentProbe() { }

    static void verify(Class<?> fixture, Class<?> runtime) throws Exception {
        var probe = DirectStateProbe.jarOrigin(fixture);
        var server = DirectStateProbe.jarOrigin(runtime);
        if (server.equals(probe) || !server.equals(DirectStateProbe.jarOrigin(Frame.class))
                || !probe.equals(DirectStateProbe.jarOrigin(DeploymentProbe.class))) {
            throw new IllegalStateException("put the server JAR before the separate probe JAR");
        }
        DirectStateProbe.verifyArtifact(server, System.getProperty("ominicat.serverSha256"));
        DirectStateProbe.verifyArtifact(probe, System.getProperty("ominicat.probeSha256"));
    }
}
