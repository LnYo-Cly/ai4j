package io.github.lnyocly.ai4j.a2ui;

import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.extension.A2uiExtension;
import io.github.lnyocly.ai4j.a2ui.macro.A2uiMacroRegistry;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiComponent;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceLifecycleState;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiFunctionHandler;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiFunctionRegistry;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiSessionDispatcher;
import io.github.lnyocly.ai4j.extension.runtime.DefaultExtensionContext;
import io.github.lnyocly.ai4j.extension.runtime.ExtensionRuntimeState;
import org.junit.Assert;
import org.junit.Test;

import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

public class A2uiRpcAndDispatcherTest {

    @Test
    public void shouldEnforceDefaultDenyAllowlistOnCallAgentFunction() {
        A2uiFunctionRegistry registry = new A2uiFunctionRegistry();
        registry.register(
                A2uiVersion.STUDIO_CATALOG_ID,
                "studio.validatePath",
                new A2uiFunctionHandler() {
                    @Override
                    public ExecutionResult execute(InvocationContext ctx) {
                        return ExecutionResult.of(Collections.singletonMap("valid", Boolean.TRUE));
                    }
                },
                A2uiFunctionRegistry.CALLER_STUDIO
        );

        // Unregistered function (e.g., bash) must be denied
        A2uiOperations.CallAgentFunctionOp bashReq = new A2uiOperations.CallAgentFunctionOp();
        bashReq.setCallId("c1");
        bashReq.setSurfaceId("s1");
        bashReq.setName("bash");
        A2uiOperations.FunctionResponseOp bashResp = registry.invoke(bashReq, A2uiFunctionRegistry.CALLER_STUDIO);
        Assert.assertFalse(bashResp.isOk());
        Assert.assertEquals("FUNCTION_NOT_ALLOWED", bashResp.getErrorCode());

        // Disallowed caller denied even for registered function
        A2uiOperations.CallAgentFunctionOp wrongCaller = new A2uiOperations.CallAgentFunctionOp();
        wrongCaller.setCallId("c2");
        wrongCaller.setSurfaceId("s1");
        wrongCaller.setCatalogId(A2uiVersion.STUDIO_CATALOG_ID);
        wrongCaller.setName("studio.validatePath");
        A2uiOperations.FunctionResponseOp deniedResp = registry.invoke(wrongCaller, A2uiFunctionRegistry.CALLER_A2A);
        Assert.assertFalse(deniedResp.isOk());
        Assert.assertEquals("CALLER_DENIED", deniedResp.getErrorCode());

        // Authorized caller succeeds
        A2uiOperations.FunctionResponseOp okResp = registry.invoke(wrongCaller, A2uiFunctionRegistry.CALLER_STUDIO);
        Assert.assertTrue(okResp.isOk());
    }

    @Test
    public void shouldEnforceSurfaceLifecycleStateMachineForBlockingAndArchivedSurfaces() throws Exception {
        A2uiSessionDispatcher dispatcher = new A2uiSessionDispatcher(new A2uiFunctionRegistry());

        // 1. Blocking form completes once and then rejects duplicate submission
        A2uiEnvelope form = A2uiEnvelope.createSurface(
                "form-1",
                A2uiVersion.BASIC_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("root", "Text").prop("text", "Fill me")),
                null
        );
        CompletableFuture<A2uiOperations.A2uiActionEvent> wait = dispatcher.registerBlockingSurface(form);
        A2uiOperations.A2uiActionEvent submit = new A2uiOperations.A2uiActionEvent();
        submit.setSurfaceId("form-1");
        submit.setName("submit");
        submit.setDataModel(Collections.<String, Object>singletonMap("name", "alice"));

        A2uiSessionDispatcher.DispatchOutcome first = dispatcher.handleInbound(
                A2uiEnvelope.action(submit), A2uiFunctionRegistry.CALLER_STUDIO);
        Assert.assertTrue(first.isAccepted());
        Assert.assertEquals(A2uiSurfaceLifecycleState.SUBMITTED, first.getSurfaceState());
        Assert.assertTrue(wait.isDone());
        Assert.assertEquals("alice", wait.get().getDataModel().get("name"));

        A2uiSessionDispatcher.DispatchOutcome duplicate = dispatcher.handleInbound(
                A2uiEnvelope.action(submit), A2uiFunctionRegistry.CALLER_STUDIO);
        Assert.assertFalse(duplicate.isAccepted());
        Assert.assertEquals("SURFACE_NOT_ACTIVE", duplicate.getErrorCode());

        // 2. Archived inline surface rejects stale action clicks
        A2uiEnvelope inline = A2uiEnvelope.createSurface(
                "inline-1",
                A2uiVersion.BASIC_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("root", "Text").prop("text", "Old Card")),
                null
        );
        dispatcher.trackOutbound(inline);
        Assert.assertEquals(Collections.singletonList("inline-1"), dispatcher.archiveActiveSurfaces());

        A2uiOperations.A2uiActionEvent stale = new A2uiOperations.A2uiActionEvent();
        stale.setSurfaceId("inline-1");
        stale.setName("apply");
        A2uiSessionDispatcher.DispatchOutcome staleRes = dispatcher.handleInbound(
                A2uiEnvelope.action(stale), A2uiFunctionRegistry.CALLER_STUDIO);
        Assert.assertFalse(staleRes.isAccepted());
        Assert.assertEquals("SURFACE_NOT_ACTIVE", staleRes.getErrorCode());

        // Recreating a surface via createSurface resets state back to ACTIVE
        dispatcher.trackOutbound(inline);
        Assert.assertEquals(A2uiSurfaceLifecycleState.ACTIVE, dispatcher.getSurface("inline-1").getState());

        // 3. Pending blocking surface expires cleanly on restart/cancel
        A2uiEnvelope form2 = A2uiEnvelope.createSurface(
                "form-2",
                A2uiVersion.BASIC_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("root", "Text").prop("text", "Pending")),
                null
        );
        CompletableFuture<A2uiOperations.A2uiActionEvent> wait2 = dispatcher.registerBlockingSurface(form2);
        Assert.assertEquals(Collections.singletonList("form-2"),
                dispatcher.expirePendingBlockingSurfaces("daemon restart"));
        Assert.assertEquals(A2uiSurfaceLifecycleState.EXPIRED, dispatcher.getSurface("form-2").getState());
        try {
            wait2.get();
            Assert.fail("Expected expired blocking future to fail");
        } catch (ExecutionException expected) {
            Assert.assertTrue(expected.getCause() instanceof IllegalStateException);
        }
    }

    @Test
    public void cordisExtensionShouldProvideRegistriesAndDisposeCleanly() {
        A2uiExtension ext = new A2uiExtension();
        ExtensionRuntimeState state = new ExtensionRuntimeState();
        DefaultExtensionContext ctx = new DefaultExtensionContext(ext.manifest(), state);
        ext.apply(ctx);
        Assert.assertTrue(ext.isActive());
        Assert.assertTrue(ctx.findService(A2uiExtension.CATALOG_REGISTRY_KEY).isPresent());
        Assert.assertTrue(ctx.findService(A2uiExtension.MACRO_REGISTRY_KEY).isPresent());
        Assert.assertTrue(ctx.findService(A2uiExtension.FUNCTION_REGISTRY_KEY).isPresent());
        Assert.assertTrue(ctx.service(A2uiExtension.CATALOG_REGISTRY_KEY) instanceof A2uiCatalogRegistry);
        Assert.assertTrue(ctx.service(A2uiExtension.MACRO_REGISTRY_KEY) instanceof A2uiMacroRegistry);
        ctx.dispose();
        Assert.assertFalse(ext.isActive());
    }
}
