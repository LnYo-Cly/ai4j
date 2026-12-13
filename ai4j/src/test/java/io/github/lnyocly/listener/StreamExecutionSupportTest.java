package io.github.lnyocly.listener;

import io.github.lnyocly.ai4j.listener.ManagedStreamListener;
import io.github.lnyocly.ai4j.listener.ResponseSseListener;
import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.listener.StreamExecutionOptions;
import io.github.lnyocly.ai4j.listener.StreamExecutionSupport;
import io.github.lnyocly.ai4j.model.ModelCallStatus;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.service.nativeapi.ChatCompletionsNativeClient;
import io.github.lnyocly.ai4j.service.nativeapi.NativeSseListener;
import io.github.lnyocly.ai4j.service.nativeapi.NativeStreamCall;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.sse.EventSource;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class StreamExecutionSupportTest {

    @Test
    public void shouldRetryBeforeFirstEventAndStopAfterSuccess() throws Exception {
        RecordingManagedStreamListener listener = new RecordingManagedStreamListener();
        AtomicInteger attempts = new AtomicInteger();

        StreamExecutionSupport.execute(
                listener,
                StreamExecutionOptions.builder().maxRetries(2).retryBackoffMs(0L).build(),
                () -> {
                    if (attempts.incrementAndGet() == 1) {
                        listener.recordFailure(new RuntimeException("connect failed"));
                    } else {
                        listener.clearFailure();
                    }
                }
        );

        Assert.assertEquals(2, attempts.get());
        Assert.assertEquals(1, listener.retries.size());
        Assert.assertEquals("connect failed|2/3", listener.retries.get(0));
        Assert.assertEquals(1, listener.prepareForRetryCalls);
        Assert.assertNull(listener.getFailure());
    }

    @Test(expected = RuntimeException.class)
    public void shouldNotRetryAfterFirstEventArrives() throws Exception {
        RecordingManagedStreamListener listener = new RecordingManagedStreamListener();
        listener.receivedEvent = true;
        AtomicInteger attempts = new AtomicInteger();

        try {
            StreamExecutionSupport.execute(
                    listener,
                    StreamExecutionOptions.builder().maxRetries(3).retryBackoffMs(0L).build(),
                    () -> {
                        attempts.incrementAndGet();
                        listener.recordFailure(new RuntimeException("stream stalled"));
                    }
            );
        } finally {
            // C1: failure after received event now propagates (no silent return);
            // retry path still must not be entered.
            Assert.assertEquals(1, attempts.get());
            Assert.assertEquals(0, listener.retries.size());
            Assert.assertEquals(0, listener.prepareForRetryCalls);
            Assert.assertNotNull(listener.getFailure());
        }
    }

    @Test
    public void shouldApplySafeDefaultTimeoutsWhenOptionsAreMissing() throws Exception {
        RecordingManagedStreamListener listener = new RecordingManagedStreamListener();

        StreamExecutionSupport.execute(listener, null, new StreamExecutionSupport.StreamStarter() {
            @Override
            public void start() {
            }
        });

        Assert.assertNotNull(listener.awaitedOptions);
        Assert.assertEquals(180_000L, StreamExecutionSupport.DEFAULT_FIRST_TOKEN_TIMEOUT_MS);
        Assert.assertEquals(180_000L, StreamExecutionSupport.DEFAULT_IDLE_TIMEOUT_MS);
        Assert.assertEquals(StreamExecutionSupport.DEFAULT_FIRST_TOKEN_TIMEOUT_MS, listener.awaitedOptions.getFirstTokenTimeoutMs());
        Assert.assertEquals(StreamExecutionSupport.DEFAULT_IDLE_TIMEOUT_MS, listener.awaitedOptions.getIdleTimeoutMs());
        Assert.assertEquals(StreamExecutionSupport.DEFAULT_MAX_RETRIES, listener.awaitedOptions.getMaxRetries());
        Assert.assertEquals(StreamExecutionSupport.DEFAULT_RETRY_BACKOFF_MS, listener.awaitedOptions.getRetryBackoffMs());
    }

    @Test(timeout = 5_000L)
    public void shouldFailImmediatelyWithoutDeadlockOnSyncStartFailureAndDispatchSseError() throws Exception {
        final AtomicInteger errorInvocations = new AtomicInteger();
        final AtomicReference<Throwable> seenError = new AtomicReference<Throwable>();
        final SseListener listener = new SseListener() {
            @Override
            protected void send() {
            }

            @Override
            protected void error(Throwable t, Response response) {
                errorInvocations.incrementAndGet();
                seenError.set(t);
            }
        };

        final IllegalArgumentException startFailure = new IllegalArgumentException("malformed baseUrl");
        StreamExecutionOptions zeroTimeouts = StreamExecutionOptions.builder()
                .firstTokenTimeoutMs(0L)
                .idleTimeoutMs(0L)
                .maxRetries(0)
                .build();

        try {
            StreamExecutionSupport.execute(listener, zeroTimeouts, new StreamExecutionSupport.StreamStarter() {
                @Override
                public void start() {
                    throw startFailure;
                }
            });
            Assert.fail("Expected synchronous start failure to be rethrown");
        } catch (IllegalArgumentException actual) {
            Assert.assertSame(startFailure, actual);
        }

        Assert.assertEquals("SseListener.error must run once on terminal failure", 1, errorInvocations.get());
        Assert.assertSame(startFailure, seenError.get());
        listener.dispatchFailure();
        Assert.assertEquals("dispatchFailure must remain idempotent", 1, errorInvocations.get());
    }

    @Test(timeout = 5_000L)
    public void shouldDispatchResponseSseListenerErrorOnlyOnTerminalAttempt() throws Exception {
        final AtomicInteger errorInvocations = new AtomicInteger();
        final AtomicReference<Response> seenResponse = new AtomicReference<Response>();
        final ResponseSseListener listener = new ResponseSseListener() {
            @Override
            protected void onEvent() {
            }

            @Override
            protected void error(Throwable t, Response response) {
                errorInvocations.incrementAndGet();
                seenResponse.set(response);
            }
        };

        final Request request = new Request.Builder().url("https://example.com/v1/responses").build();
        final Response failedResponse = new Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(503)
                .message("Service Unavailable")
                .body(ResponseBody.create("{\"error\":{\"message\":\"unavailable\"}}", MediaType.get("application/json")))
                .build();
        final EventSource stubEventSource = new EventSource() {
            @Override
            public Request request() {
                return request;
            }

            @Override
            public void cancel() {
            }
        };
        final AtomicInteger attempts = new AtomicInteger();

        try {
            StreamExecutionSupport.execute(
                    listener,
                    StreamExecutionOptions.builder().maxRetries(1).retryBackoffMs(0L).build(),
                    new StreamExecutionSupport.StreamStarter() {
                        @Override
                        public void start() {
                            attempts.incrementAndGet();
                            listener.onFailure(stubEventSource, new RuntimeException("attempt failed"), failedResponse);
                        }
                    });
            Assert.fail("Expected RuntimeException");
        } catch (RuntimeException expected) {
            Assert.assertEquals("attempt failed", expected.getMessage());
        }

        Assert.assertEquals(2, attempts.get());
        Assert.assertEquals("error callback must run once on terminal failure, not on retried attempts",
                1, errorInvocations.get());
        Assert.assertSame(failedResponse, seenResponse.get());
    }

    @Test(timeout = 5_000L)
    public void shouldNotDeadlockNativeClientStreamOnSyncRequestBuildFailure() throws Exception {
        ChatCompletionsNativeClient client = ChatCompletionsNativeClient.of("not-a-valid-url", "test-key");
        ChatCompletion req = ChatCompletion.builder()
                .model("gpt-4o-mini")
                .message(ChatMessage.withUser("hi"))
                .build();
        final CountDownLatch callbackLatch = new CountDownLatch(1);
        final AtomicReference<Throwable> callbackFailure = new AtomicReference<Throwable>();
        NativeStreamCall call = client.chatCompletionStream(req, new NativeSseListener() {
            @Override
            public void onEvent(String id, String type, String data) {
            }

            @Override
            public void onFailure(Throwable failure) {
                callbackFailure.set(failure);
                callbackLatch.countDown();
            }
        });

        Assert.assertTrue("stream with zero timeouts must settle immediately on sync build error",
                call.await(3, TimeUnit.SECONDS));
        Assert.assertTrue("onFailure callback must be delivered promptly",
                callbackLatch.await(3, TimeUnit.SECONDS));
        Assert.assertEquals(ModelCallStatus.FAILED, call.status());
        Assert.assertNotNull(call.failure());
        Assert.assertNotNull(callbackFailure.get());
    }

    @Test
    public void shouldHonorConfiguredDefaultTimeoutOverrides() throws Exception {
        RecordingManagedStreamListener listener = new RecordingManagedStreamListener();
        String firstTokenPrevious = System.getProperty(StreamExecutionSupport.DEFAULT_FIRST_TOKEN_TIMEOUT_PROPERTY);
        String idlePrevious = System.getProperty(StreamExecutionSupport.DEFAULT_IDLE_TIMEOUT_PROPERTY);
        String retriesPrevious = System.getProperty(StreamExecutionSupport.DEFAULT_MAX_RETRIES_PROPERTY);
        String backoffPrevious = System.getProperty(StreamExecutionSupport.DEFAULT_RETRY_BACKOFF_PROPERTY);
        try {
            System.setProperty(StreamExecutionSupport.DEFAULT_FIRST_TOKEN_TIMEOUT_PROPERTY, "1234");
            System.setProperty(StreamExecutionSupport.DEFAULT_IDLE_TIMEOUT_PROPERTY, "5678");
            System.setProperty(StreamExecutionSupport.DEFAULT_MAX_RETRIES_PROPERTY, "2");
            System.setProperty(StreamExecutionSupport.DEFAULT_RETRY_BACKOFF_PROPERTY, "250");

            StreamExecutionSupport.execute(listener, null, new StreamExecutionSupport.StreamStarter() {
                @Override
                public void start() {
                }
            });

            Assert.assertNotNull(listener.awaitedOptions);
            Assert.assertEquals(1234L, listener.awaitedOptions.getFirstTokenTimeoutMs());
            Assert.assertEquals(5678L, listener.awaitedOptions.getIdleTimeoutMs());
            Assert.assertEquals(2, listener.awaitedOptions.getMaxRetries());
            Assert.assertEquals(250L, listener.awaitedOptions.getRetryBackoffMs());
        } finally {
            restoreProperty(StreamExecutionSupport.DEFAULT_FIRST_TOKEN_TIMEOUT_PROPERTY, firstTokenPrevious);
            restoreProperty(StreamExecutionSupport.DEFAULT_IDLE_TIMEOUT_PROPERTY, idlePrevious);
            restoreProperty(StreamExecutionSupport.DEFAULT_MAX_RETRIES_PROPERTY, retriesPrevious);
            restoreProperty(StreamExecutionSupport.DEFAULT_RETRY_BACKOFF_PROPERTY, backoffPrevious);
        }
    }

    private static final class RecordingManagedStreamListener implements ManagedStreamListener {
        private Throwable failure;
        private boolean receivedEvent;
        private boolean cancelRequested;
        private int prepareForRetryCalls;
        private final List<String> retries = new ArrayList<String>();
        private StreamExecutionOptions awaitedOptions;

        @Override
        public void awaitCompletion(StreamExecutionOptions options) {
            this.awaitedOptions = options;
        }

        @Override
        public Throwable getFailure() {
            return failure;
        }

        @Override
        public void recordFailure(Throwable failure) {
            this.failure = failure;
        }

        @Override
        public void clearFailure() {
            this.failure = null;
        }

        @Override
        public void prepareForRetry() {
            prepareForRetryCalls += 1;
            clearFailure();
            receivedEvent = false;
        }

        @Override
        public boolean hasReceivedEvent() {
            return receivedEvent;
        }

        @Override
        public boolean isCancelRequested() {
            return cancelRequested;
        }

        @Override
        public void onRetrying(Throwable failure, int attempt, int maxAttempts) {
            String message = failure == null ? "unknown" : failure.getMessage();
            retries.add(message + "|" + attempt + "/" + maxAttempts);
        }
    }

    private static void restoreProperty(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}
