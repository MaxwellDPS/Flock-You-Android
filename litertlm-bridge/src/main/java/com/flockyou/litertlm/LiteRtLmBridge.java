package com.flockyou.litertlm;

import com.google.ai.edge.litertlm.Backend;
import com.google.ai.edge.litertlm.Content;
import com.google.ai.edge.litertlm.Contents;
import com.google.ai.edge.litertlm.Conversation;
import com.google.ai.edge.litertlm.ConversationConfig;
import com.google.ai.edge.litertlm.Engine;
import com.google.ai.edge.litertlm.EngineConfig;
import com.google.ai.edge.litertlm.LogSeverity;
import com.google.ai.edge.litertlm.Message;
import com.google.ai.edge.litertlm.SamplerConfig;

import java.util.Collections;
import java.util.concurrent.CancellationException;

/**
 * One loaded LiteRT-LM model. See the module's build file for why this is Java.
 *
 * Every {@link #generate} call runs in its own conversation, so requests do not share history:
 * the app sends independent analysis prompts, not a chat.
 *
 * Threading: {@link #open} and {@link #generate} block (loading can take around ten seconds)
 * and must not run on the main thread. One {@link #generate} at a time; {@link #cancel} may be
 * called from another thread while it runs.
 */
public final class LiteRtLmBridge implements AutoCloseable {

    /** Version of the bundled LiteRT-LM runtime. */
    public static final String RUNTIME_VERSION = "0.16.1";

    /** Thrown by {@link #generate} when {@link #cancel} stopped it. */
    public static final class GenerationCancelledException extends RuntimeException {
        GenerationCancelledException() {
            super("LiteRT-LM generation was cancelled");
        }
    }

    private final Engine engine;
    private final Object conversationLock = new Object();
    private Conversation activeConversation;

    private LiteRtLmBridge(Engine engine) {
        this.engine = engine;
    }

    /**
     * Load a model.
     *
     * @param modelPath absolute path of a .litertlm file
     * @param useGpu GPU (OpenCL) backend when true, CPU otherwise
     * @param maxTokens size of the context window, input and output together
     * @param cacheDir directory for the runtime's compiled-model cache
     * @throws RuntimeException when the model cannot be loaded on that backend
     */
    public static LiteRtLmBridge open(String modelPath, boolean useGpu, int maxTokens, String cacheDir) {
        try {
            Engine.Companion.setNativeMinLogSeverity(LogSeverity.ERROR);
        } catch (Throwable ignored) {
            // Logging level only
        }
        Backend backend = useGpu ? new Backend.GPU() : new Backend.CPU();
        EngineConfig config = new EngineConfig(modelPath, backend, null, null, maxTokens, null, cacheDir);
        Engine engine = new Engine(config);
        try {
            engine.initialize();
        } catch (Throwable t) {
            try {
                engine.close();
            } catch (Throwable ignored) {
                // Already failing
            }
            throw t;
        }
        return new LiteRtLmBridge(engine);
    }

    /**
     * Answer one prompt. The prompt is plain text: the runtime applies the model's own chat
     * template, so it must not carry turn markers.
     *
     * @return the model's text, or null when it produced none
     * @throws GenerationCancelledException when {@link #cancel} stopped it
     */
    public String generate(String prompt, int topK, double topP, double temperature) {
        SamplerConfig sampler = new SamplerConfig(topK, topP, temperature, 0);
        ConversationConfig config = new ConversationConfig(
                (Contents) null, Collections.emptyList(), Collections.emptyList(), sampler);
        Conversation conversation = engine.createConversation(config);
        synchronized (conversationLock) {
            activeConversation = conversation;
        }
        try {
            Message reply = conversation.sendMessage(prompt);
            return textOf(reply);
        } catch (CancellationException e) {
            // Not a coroutine cancellation of the caller: keep it from being read as one.
            throw new GenerationCancelledException();
        } finally {
            synchronized (conversationLock) {
                activeConversation = null;
            }
            try {
                conversation.close();
            } catch (Throwable ignored) {
                // Nothing to do for a conversation that will not close
            }
        }
    }

    /** Stop a running {@link #generate}; no effect when none is running. */
    public void cancel() {
        synchronized (conversationLock) {
            if (activeConversation != null) {
                try {
                    activeConversation.cancelProcess();
                } catch (Throwable ignored) {
                    // The generation ends on its own
                }
            }
        }
    }

    @Override
    public void close() {
        engine.close();
    }

    private static String textOf(Message message) {
        if (message == null || message.getContents() == null) return null;
        StringBuilder text = new StringBuilder();
        for (Content content : message.getContents().getContents()) {
            if (content instanceof Content.Text) {
                text.append(((Content.Text) content).getText());
            }
        }
        return text.length() == 0 ? null : text.toString();
    }
}
