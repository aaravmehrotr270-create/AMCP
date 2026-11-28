package io.github.amcp.net;

/**
 * Client-side sink for payloads. The client package installs an implementation,
 * so the network package never references client classes (keeps the package
 * graph acyclic).
 */
public interface ClientDispatch {
    void open(OpenConfigPayload payload);

    void result(ConfigResultPayload payload);

    void skin(SkinSyncPayload payload);

    void vision(VisionRequestPayload payload);

    void projection(BuildProjectionPayload payload);

    void models(ModelsListPayload payload);
}
