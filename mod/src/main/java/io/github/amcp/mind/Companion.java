package io.github.amcp.mind;

import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.UserMessage;

/** One AiServices interface; the system persona is supplied by MindRuntime per character. */
public interface Companion {
    String react(@UserMessage String message);

    TokenStream reactStream(@UserMessage String message);
}
