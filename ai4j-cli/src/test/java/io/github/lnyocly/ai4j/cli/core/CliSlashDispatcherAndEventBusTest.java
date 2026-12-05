package io.github.lnyocly.ai4j.cli.core;

import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolResult;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public class CliSlashDispatcherAndEventBusTest {

    @Test
    public void test_slash_dispatcher_exact_command_arg_and_fallback_routing() throws Exception {
        CliSlashDispatcher<String> dispatcher = new CliSlashDispatcher<String>()
                .onExact("/help", (state, cmd, arg) -> CliSlashDispatcher.Result.stay(state + ":help"))
                .onExact("/exit", (state, cmd, arg) -> CliSlashDispatcher.Result.exit(state + ":exit"))
                .onCommand("/model", (state, cmd, arg) -> CliSlashDispatcher.Result.stay(state + ":model:" + arg));

        CliSlashDispatcher.Result<String> help = dispatcher.dispatch("s0", "  /HELP  ", (s, c, a) -> CliSlashDispatcher.Result.stay("fallback"));
        Assert.assertFalse(help.isExitRequested());
        Assert.assertEquals("s0:help", help.getState());

        CliSlashDispatcher.Result<String> exactOnlyDoesNotSwallowArgs = dispatcher.dispatch(
                "s0",
                "/help extra",
                (s, c, a) -> CliSlashDispatcher.Result.stay(s + ":fallback:" + c + ":" + a)
        );
        Assert.assertEquals("s0:fallback:/help:extra", exactOnlyDoesNotSwallowArgs.getState());

        CliSlashDispatcher.Result<String> cmdWithArgs = dispatcher.dispatch("s0", "/Model   glm-4.7 ", null);
        Assert.assertEquals("s0:model:glm-4.7", cmdWithArgs.getState());

        CliSlashDispatcher.Result<String> cmdNoArgs = dispatcher.dispatch("s0", "/model", null);
        Assert.assertEquals("s0:model:", cmdNoArgs.getState());

        CliSlashDispatcher.Result<String> exit = dispatcher.dispatch("s0", "/exit", null);
        Assert.assertTrue(exit.isExitRequested());
        Assert.assertEquals("s0:exit", exit.getState());

        CliSlashDispatcher.Result<String> blank = dispatcher.dispatch("s0", "   ", (s, c, a) -> CliSlashDispatcher.Result.exit("should-not-run"));
        Assert.assertFalse(blank.isExitRequested());
        Assert.assertEquals("s0", blank.getState());
    }

    @Test
    public void test_ui_event_bus_subscribe_publish_and_unsubscribe() throws Exception {
        CliUiEventBus bus = new CliUiEventBus();
        List<CliUiEvent> received = new ArrayList<CliUiEvent>();

        AutoCloseable sub1 = bus.subscribe(received::add);
        AutoCloseable sub2 = bus.subscribe(event -> {
            if (event.getType() == CliUiEvent.Type.ERROR) {
                received.add(event);
            }
        });
        Assert.assertEquals(2, bus.subscriberCount());

        CliUiEvent ok = CliUiEvent.builder(CliUiEvent.Type.SYSTEM_NOTE)
                .sessionId("sess-1")
                .text("hello")
                .build();
        bus.publish(ok);
        Assert.assertEquals(1, received.size());
        Assert.assertEquals("hello", received.get(0).getText());

        sub1.close();
        Assert.assertEquals(1, bus.subscriberCount());

        CliUiEvent err = CliUiEvent.builder(CliUiEvent.Type.ERROR)
                .sessionId("sess-1")
                .error(true)
                .text("boom")
                .build();
        bus.publish(err);
        Assert.assertEquals(2, received.size());
        Assert.assertTrue(received.get(1).isError());

        sub2.close();
        Assert.assertEquals(0, bus.subscriberCount());
    }

    @Test
    public void test_headless_ui_event_bridge_maps_turn_and_session_callbacks() {
        CliUiEventBus bus = new CliUiEventBus();
        List<CliUiEvent> events = new ArrayList<CliUiEvent>();
        bus.subscribe(events::add);

        HeadlessUiEventBridge bridge = new HeadlessUiEventBridge(bus);
        bridge.onTurnStarted(null, "turn-1", "inspect pom.xml");
        bridge.onReasoningDelta(null, "turn-1", 1, "thinking...");
        bridge.onAssistantDelta(null, "turn-1", 1, "answer delta");

        AgentToolCall call = AgentToolCall.builder()
                .callId("call-1")
                .name("bash")
                .arguments("{\"command\":\"ls\"}")
                .build();
        bridge.onToolCall(null, "turn-1", 1, call);

        AgentToolResult toolResult = AgentToolResult.builder()
                .callId("call-1")
                .name("bash")
                .output("ok")
                .build();
        bridge.onToolResult(null, "turn-1", 1, call, toolResult, true);

        bridge.onTurnCompleted(null, "turn-1", "final text", false);
        bridge.onTurnError(null, "turn-1", 2, "failure detail");

        SessionEvent teamEvent = SessionEvent.builder()
                .sessionId("sess-2")
                .type(SessionEventType.TEAM_MESSAGE)
                .turnId("turn-1")
                .step(2)
                .summary("worker done")
                .payload(Collections.<String, Object>singletonMap("from", "w1"))
                .build();
        bridge.onSessionEvent(null, teamEvent);

        SessionEvent compactEvent = SessionEvent.builder()
                .sessionId("sess-2")
                .type(SessionEventType.COMPACT)
                .summary("compacted")
                .build();
        bridge.onSessionEvent(null, compactEvent);

        Assert.assertEquals(9, events.size());
        Assert.assertEquals(CliUiEvent.Type.TURN_STARTED, events.get(0).getType());
        Assert.assertEquals(CliUiEvent.Type.THINKING_DELTA, events.get(1).getType());
        Assert.assertEquals(CliUiEvent.Type.ASSISTANT_DELTA, events.get(2).getType());
        Assert.assertEquals(CliUiEvent.Type.TOOL_STARTED, events.get(3).getType());
        Assert.assertEquals("bash", events.get(3).getTitle());
        Assert.assertEquals(CliUiEvent.Type.TOOL_FINISHED, events.get(4).getType());
        Assert.assertTrue(events.get(4).isError());
        Assert.assertEquals(CliUiEvent.Type.TURN_COMPLETED, events.get(5).getType());
        Assert.assertEquals("final text", events.get(5).getText());
        Assert.assertEquals(CliUiEvent.Type.ERROR, events.get(6).getType());
        Assert.assertTrue(events.get(6).isError());
        Assert.assertEquals(CliUiEvent.Type.TEAM_UPDATED, events.get(7).getType());
        Assert.assertEquals(CliUiEvent.Type.SYSTEM_NOTE, events.get(8).getType());
        Assert.assertEquals("COMPACT", events.get(8).getTitle());

        AtomicBoolean failedNull = new AtomicBoolean(false);
        try {
            new HeadlessUiEventBridge(null);
        } catch (IllegalArgumentException expected) {
            failedNull.set(true);
        }
        Assert.assertTrue(failedNull.get());
    }
}
