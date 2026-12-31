package io.github.lnyocly.listener;

import io.github.lnyocly.ai4j.listener.ResponseSseListener;
import io.github.lnyocly.ai4j.platform.openai.response.entity.ResponseStreamEvent;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class ResponseSseListenerTest {
    private static final class RecordingListener extends ResponseSseListener {
        final List<String> text = new ArrayList<>();
        final List<String> arguments = new ArrayList<>();

        @Override
        protected void onEvent() {
            text.add(getCurrText());
            arguments.add(getCurrFunctionArguments());
        }

        void emit(String type, String value) {
            ResponseStreamEvent event = new ResponseStreamEvent();
            event.setType("response." + type);
            if (type.endsWith(".delta")) {
                event.setDelta(value);
            } else if (type.equals("function_call_arguments.done")) {
                event.setArguments(value);
            } else {
                event.setText(value);
            }
            accept(event);
        }
    }

    @Test
    public void finalValuesDoNotRepeatFragmentsOrLeakIntoTheNextCallback() {
        RecordingListener listener = new RecordingListener();
        listener.emit("reasoning_summary_text.delta", "see ");
        listener.emit("reasoning_summary_text.delta", "index");
        listener.emit("reasoning_summary_text.done", "see index");
        listener.emit("output_text.delta", "two ");
        listener.emit("output_text.delta", "rows");
        listener.emit("output_text.done", "two rows");
        listener.emit("function_call_arguments.delta", "{\"limit\":");
        listener.emit("function_call_arguments.delta", "2}");
        listener.emit("function_call_arguments.done", "{\"limit\":2}");

        assertEquals("see index", listener.getReasoningSummary().toString());
        assertEquals("two rows", listener.getOutputText().toString());
        assertEquals("{\"limit\":2}", listener.getFunctionArguments().toString());
        assertEquals(Arrays.asList("", "", "", "two ", "rows", "", "", "", ""), listener.text);
        assertEquals(Arrays.asList("", "", "", "", "", "", "{\"limit\":", "2}", ""), listener.arguments);
    }

    @Test
    public void finalValuesSupplyMissingDeltasIndependently() {
        RecordingListener listener = new RecordingListener();
        listener.emit("reasoning_summary_text.done", "summary");
        listener.emit("function_call_arguments.done", "{}");
        listener.emit("output_text.done", "answer");

        assertEquals("summary", listener.getReasoningSummary().toString());
        assertEquals("{}", listener.getFunctionArguments().toString());
        assertEquals("answer", listener.getOutputText().toString());
        assertEquals(Arrays.asList("", "", "answer"), listener.text);
        assertEquals(Arrays.asList("", "{}", ""), listener.arguments);
    }
}
